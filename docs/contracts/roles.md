# Roles y permisos

Quién puede llamar a cada función de los cinco contratos v2 y de `pocket`, qué significa tener cada clave y dos procedimientos para quien tiene la del admin. Todo sale del código de `main`, comprobado contra `raiz_common::require_admin`, `raiz_common::require_operator`, `raiz_common::require_auth_of` y `GovernanceContract::require_issuing_authority`.

Lo primero:

- **Quien tenga la clave del admin puede cambiar el código y las reglas de todos los contratos, sin retardo ni segunda firma.** `upgrade` (`raiz_common::upgrade`) solo exige la autorización del admin guardado. No hay espera ni otra firma.
- **Por eso el admin va en frío (D-26), y su clave nunca entra en CI ni en el relayer.**
  - El constructor no pide la firma del admin: solo guarda su dirección (`raiz_common::init_roles` o `init_admin`). El despliegue lo puede hacer otra cuenta.
  - Ninguna función cambia el admin una vez desplegado el contrato.
- **La cuenta del operador registra comercios y emite y revoca credenciales.** Es la cuenta por la que firma el relayer, en caliente.
- **Quien emite las credenciales decide quién vota en las propuestas futuras.** En un territorio sin admin propio, emite el operador.

## Los roles

| Rol | Qué es | Dónde vive su clave | Cómo lo comprueba el código |
|---|---|---|---|
| Admin | La dirección que recibe el constructor, en todos los contratos | En frío. Nunca en CI ni en el relayer | `raiz_common::require_admin` |
| Operador | La dirección que recibe el constructor en el Pool, Governance y Rewards; la cambia el admin con `set_operator`. El Treasury, el adaptador y `pocket` no tienen operador | El relayer: es la cuenta por la que firma | `raiz_common::require_operator`, y `PoolContract::require_operator_or` donde también vale otra dirección |
| Admin de un territorio | La dirección que el admin nombra con `set_territory_admin` en Governance. Desde entonces es la autoridad emisora del territorio, en lugar del operador | Quien designe el admin | `GovernanceContract::require_issuing_authority` |
| Pagador, comercio, residente, artesano | Quien firma su propia llamada | Su wallet | `require_auth` sobre el argumento (`payer`, `caller`, `proposer`, `resident`, `artisan`) |
| Cualquiera | Sin firma | — | — |

Además, dos contratos actúan como rol de otros:

- el Treasury en el Pool y en Governance;
- el Pool en Rewards y en el adaptador.

Lo comprueba `raiz_common::require_auth_of`, que lee la dirección guardada en el constructor: la llamada tiene que venir de ese contrato.

La palabra "operador" nombra tres cosas distintas:

- **la cuenta del operador**, el rol en cadena de esta página;
- **las llaves del operador**, con las que una persona firma peticiones HTTP al relayer, nunca transacciones. Cada llave sirve para una sola cosa: invitaciones (`invites`), alta de territorios y baja de comercios (`registry`) o revocación de credenciales (`credentials`). Están explicadas en [el manual del relayer](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md#llaves-del-operador-y-sus-propósitos);
- **la clave de los recibos**, que [la especificación del pago diferido](../protocol/pocket-envelope-v1.md) llama "clave del operador". Con ella el relayer firma que un bolsillo está en la cadena y qué nivel tiene cada llave. No firma transacciones ni mueve fondos.

Son claves distintas, con custodias distintas. Rotar la cuenta del operador no cambia las demás.

## Función por función

Las funciones que cambian estado. Las lecturas (`version`, `config`, `get_*`, `list_*`, `shares_of`, `total_shares`, `value_of` y `apy_hint`) las puede llamar cualquiera y no cambian nada.

| Contrato | Función | Quién | Comprobación | Test |
|---|---|---|---|---|
| Los cinco | `upgrade` | admin | `raiz_common::upgrade` → `require_admin` | CT-UPG-01 a 05 (`contracts/upgrade/tests/upgrade/main.rs`) |
| Pool, Governance, Rewards | `set_operator` | admin | `raiz_common::set_operator` → `require_admin` | `ct_role_01_only_the_admin_sets_the_operator` |
| Pool | `set_cushion_bps` | admin | `require_admin` | `ct_role_01_only_the_admin_sets_the_cushion` |
| Governance | `set_territory_admin` | admin | `require_admin` | `ct_role_01_only_the_admin_names_a_territory_admin` |
| Adaptador | `claim_blnd` | admin | `require_admin` | `ct_role_01_only_the_admin_claims_blnd` |
| Pool | `register_territory` | operador | `require_operator` | `ct_role_01_only_the_operator_registers_territories` |
| Pool | `register_merchant` | operador | `require_operator` | `ct_role_01_only_the_operator_registers_merchants` |
| Pool | `deregister_merchant` | operador o el propio comercio | `require_operator_or` | `ct_role_01_only_the_merchant_or_the_operator_deregister_a_merchant` |
| Pool | `deposit_idle_to_vault` | operador o el Treasury | `require_operator_or` | `ct_role_01_only_operator_or_treasury_deposit_idle_funds` |
| Pool | `redeem_from_vault` | operador o el Treasury | `require_operator_or` | `ct_role_01_only_operator_or_treasury_redeem_from_the_vault` |
| Governance | `issue_credential`, `revoke_credential` | La autoridad emisora del territorio: su admin si lo tiene; si no, el operador | `require_issuing_authority` | `ct_role_01_without_a_territory_admin_only_the_operator_issues`, `ct_role_01_with_a_territory_admin_only_that_admin_issues`, `ct_role_02_a_territory_admin_issues_only_in_their_territory`, `ct_cred_01_*` |
| Rewards | `register_reward` | operador | `require_operator` | `ct_role_01_only_the_operator_registers_rewards` |
| Pool | `withdraw_to` | el Treasury | `require_auth_of` | `ct_role_01_only_the_treasury_withdraws` |
| Governance | `mark_executed` | el Treasury | `require_auth_of` | `ct_role_01_only_the_treasury_marks_a_proposal_executed` |
| Rewards | `accrue_points` | el Pool | `require_auth_of` | `ct_role_01_only_the_pool_accrues_points`, `ct_role_02_the_payer_cannot_credit_their_own_points` |
| Adaptador | `deposit`, `withdraw` | el Pool | `require_auth_of` | `ct_role_01_only_the_pool_deposits`, `ct_role_01_only_the_pool_withdraws` |
| Pool | `pay_merchant` | el pagador | `payer.require_auth()` | `ct_pay_05_the_payer_signs_the_merchant_the_price_and_the_flag`, `ct_role_05_a_payment_needs_only_the_payer_and_reaches_rewards` |
| Governance | `create_proposal`, `vote` | un residente con credencial del territorio | `require_auth` y la credencial | `test_create_proposal_non_resident_rejected`, `test_vote_rejects_non_resident` |
| Rewards | `redeem` | el pagador que tiene los puntos | `payer.require_auth()` | `test_redeem_happy_path`, `test_redeem_insufficient_points` |
| Rewards | `claim_redemption` | el artesano del premio | `artisan.require_auth()` y la comparación con el premio | `test_claim_redemption_by_artisan`, `test_claim_redemption_rejects_non_artisan` |
| Governance | `tally` | cualquiera | — | `test_tally_*` |
| Treasury | `execute_proposal` | cualquiera | — | `ct_role_01_executing_needs_nobodys_authorization` |
| `pocket` | `upgrade` | admin | `raiz_common::upgrade` → `require_admin` | `only_the_admin_upgrades_pocket_and_open_pockets_stay` |
| `pocket` | `open` | quien paga | `payer.require_auth()` | `open_needs_the_payers_signature_over_these_arguments` |
| `pocket` | `redeem` | cualquiera que traiga un sobre firmado por una llave del bolsillo | `secp256r1_verify` sobre el mensaje que rearma el contrato | `pool_v2_payment_with_contract_payer_real_auth`, `malformed_signature`, `tampered_*`, `replay_*` |
| `pocket` | `refund` | cualquiera, después de `redeem_until`. El dinero solo vuelve a quien abrió | — | `refund_after_redeem_until`, `refund_at_redeem_until`, `each_refund_goes_to_its_own_payer` |

Nombrar a otro como `caller` o `issuer` no presta su rol: la dirección nombrada tiene que firmar. Lo comprueban:

- `ct_role_02_naming_another_caller_does_not_lend_their_role` y `ct_role_02_naming_the_merchant_or_the_operator_does_not_deregister`, en el Pool;
- `ct_role_02_naming_the_issuing_authority_does_not_lend_its_role`, en Governance;
- `ct_role_02_nobody_takes_the_place_of_the_treasury`, en el Treasury.

## Lo que puede el admin

- **`upgrade` en los cinco contratos.** Cambia el código, y con él cualquier regla: el aporte del 2 %, que es una constante del Pool; el quórum; quién puede mover el fondo. El estado y las referencias siguen (CT-UPG-06). Ver [reference.md](reference.md#común-a-los-cinco). La app solo firma un pago si autoriza dos cosas: el precio al comercio y el aporte al Pool. Si otro código del Pool pide algo más a quien paga, las apps instaladas no podrán pagar.
- **`set_operator` en el Pool, Governance y Rewards.** Nombra al operador. El Treasury y el adaptador no tienen operador.
- **`set_territory_admin` en Governance.** Nombra a la autoridad emisora de un territorio, es decir, a quien decide quién vota allí.
- **`set_cushion_bps` en el Pool.** Fija el colchón, de 0 a 10 000 bps.
- **`claim_blnd` en el adaptador.** Envía las emisiones de BLND del adaptador a la dirección que elija.
- **`upgrade` en `pocket`.** Es lo único que puede hacer ahí. Pero `pocket` guarda los fondos de todos los bolsillos abiertos, y con otro código podría llevárselos.

Ninguna función del admin transfiere el fondo de un territorio. Lo que sale del fondo sale por `withdraw_to`, que solo acepta al Treasury, y el Treasury solo paga propuestas aprobadas. Pero el admin puede cambiar ese código con `upgrade`, y en ningún sitio hay retardo ni segunda firma.

## Un relayer comprometido

Quien controle la cuenta del operador puede hacer, según el código:

- **Registrar territorios y comercios falsos.** Un pago va a la dirección del comercio que elige el pagador.
- **Dar de baja comercios legítimos.** Se pueden volver a registrar.
- **Emitir y revocar credenciales en los territorios sin admin propio.**
  - Una credencial emitida antes de crear una propuesta vota en ella (`GovernanceContract::vote`).
  - Con credenciales suyas en número suficiente, sus titulares crean una propuesta y la aprueban: el quórum es el 30 % del censo al crearla, y basta la mayoría simple.
  - Cualquiera la ejecuta cuando cierra, como pronto a los 3 días, y el Treasury paga del fondo del territorio a quien diga la propuesta.
  - Revocar después no lo evita: los votos emitidos siguen contando y el censo de la propuesta no cambia (`ct_cred_04_votes_cast_by_a_revoked_credential_still_count`, `ct_cred_05_*`).
- **Registrar premios.** No hay función para borrarlos.
- **Mover fondos entre el Pool y el adaptador,** dentro del colchón (`deposit_idle_to_vault`, `redeem_from_vault`). El dinero queda en el Pool, el adaptador y Blend, a cuenta del mismo territorio.

No puede:

- `upgrade`, `set_operator`, `set_cushion_bps`, `set_territory_admin` ni `claim_blnd`, que son del admin;
- pagar del fondo fuera de una propuesta aprobada;
- emitir ni revocar en un territorio con admin propio.

La decisión D-26 del plan resume lo peor como "registrar comercios falsos y emitir o revocar credenciales". El código deja algo más: registrar territorios y premios, dar de baja comercios y mover fondos entre el Pool y el adaptador. Y emitir credenciales es decidir quién vota.

**Cómo lo corta el admin.** Con `set_operator` en el Pool, en Governance y en Rewards, hacia una cuenta nueva: es el [procedimiento (a)](#a-rotar-el-operador). Desde ese momento, la cuenta anterior no puede llamar a nada del operador. Lo que ya hizo se queda:

- Los comercios falsos los da de baja el operador nuevo.
- Las credenciales las revoca la autoridad emisora.
- Los premios no se pueden borrar.
- Una propuesta ya creada sigue su curso: no hay función para anularla.

Para un territorio concreto, el admin puede además nombrarle admin propio con `set_territory_admin`. Desde entonces el operador ya no emite ni revoca en ese territorio.

### Lo que rotar no para

La revisión adversarial del E2 lo comprobó con los cinco contratos (`adv_role_rotating_the_operator_does_not_stop_a_vote_it_already_won`):

1. En un territorio sin admin propio, el operador comprometido emite 11 credenciales a direcciones suyas.
2. Un ledger después, una de ellas propone todo el fondo para el atacante y las 11 votan a favor. Los 10 residentes legítimos votan en contra.
3. Una hora después, el admin rota el operador en Governance y en el Pool, y el operador nuevo revoca las 11 credenciales.
4. A los 3 días, cualquiera ejecuta la propuesta y el fondo sale: el censo y los votos son los de cuando se creó y se votó.

Rotar y revocar no tocan los votos emitidos ni el censo de una propuesta ya creada (CT-CRED-04 y 05). La única defensa es un `upgrade` de Governance, del Treasury o del Pool antes de que alguien la ejecute. Invertir el fondo en el adaptador no sirve: `execute_proposal` rescata las shares antes de pagar. El ataque se puede lanzar a la vez en todos los territorios sin admin propio.

La decisión D-26 dice que el admin corta a un relayer comprometido con `set_operator`. Para lo que ya se votó, no es así. Nombrar un admin propio en cada territorio evita que el operador sea su autoridad emisora. Aparte de eso y de un `upgrade`, no hay otra defensa: entre el recuento y el pago no hay espera, y una propuesta no se puede anular.

**El operador como admin de un territorio.** `set_territory_admin` acepta cualquier dirección, también la del operador. Si el operador saliente administra algún territorio, rotarlo no le quita ese papel: sigue emitiendo y revocando allí (`adv_role_rotating_the_operator_leaves_it_the_territories_it_administers`). `set_territory_admin` no publica eventos y ninguna función lee `TerritoryAdmin`: la lista la lleva el admin, que es quien los nombra, o se lee la entrada de cada territorio con `stellar contract read`.

## Procedimientos para quien tiene la clave del admin

**Con los contratos oficiales no se ha ejecutado ninguno.** Los dos se ensayaron en testnet el 29 de diciembre de 2026, con la CLI 30.0.1 y contratos de ensayo, y salieron como están escritos:

| Qué se ensayó | Qué pasó | Lo que costó |
|---|---|---|
| Rotar el operador en [el Pool](https://stellar.expert/explorer/testnet/tx/6cccaef54a3feb6b9df5d0751a5fe0bb0c234fa41c65a65df5257f5d37d13424), [Governance](https://stellar.expert/explorer/testnet/tx/3fe7c25c75bb142118031dd6f42e448c23429e8859b83b123f5919861e8043c8) y [Rewards](https://stellar.expert/explorer/testnet/tx/51e0d710cbc6c31a38c0d2785b07423a66602317960327d1a7d8cb22003378f5) | En el Pool, `deregister_merchant` simulada con el operador anterior falla con 101, y con el nuevo pasa | 0,0004 XLM cada una |
| Actualizar el Pool a otro código | El código nuevo quedó vivo 240 589 ledgers desde que se subió | [Subirlo](https://stellar.expert/explorer/testnet/tx/f031901ce50612c2e5c89cf1ccd85d2034cbcc987ea1baaef07f387b18fee923), 2,43 XLM. [`upgrade`](https://stellar.expert/explorer/testnet/tx/40b441a781a6de83badde1f47ce600b33f08ffadd191409008e815466ed970be), 2,39 XLM |
| Actualizar `pocket` a otro código | El código nuevo quedó en el plazo máximo de la red | [Subirlo](https://stellar.expert/explorer/testnet/tx/dd1b6806c88ce42b4bd7dbed833813ed5802fa8439a5fcf61707c4fa64694a8e), 2,00 XLM. [`upgrade`](https://stellar.expert/explorer/testnet/tx/2a7f89cd23e900124921c82330a3da1b3e3d095b274cfd3c9f357890f9b7fcaa), 49,27 XLM |

El otro código era el mismo con la feature `upgrade-fixture`, que solo cambia `version()`. `config` quedó igual en los dos, y volver al código de antes costó menos de 0,01 XLM.

**Actualizar `pocket` es lo caro,** porque paga llevar el código nuevo de 7 días a unos 180. Los XLM salen de la cuenta del admin.

No se ha ensayado firmar con un Ledger, ni un código que cambie la interfaz o lo que se guarda. Los comandos que no se usaron ahí se comprobaron contra `--help`.

Convenciones:

- `$ADMIN` es la dirección `G…` del admin. **Esa cuenta tiene que existir en la red y tener XLM,** porque paga la comisión; si no, la primera orden contesta `Account not found`. El despliegue no la crea. La crea Friendbot con la dirección, sin la clave: `curl "https://friendbot.stellar.org/?addr=$ADMIN"`. La de v2 y `pocket` existe [desde el 29 de diciembre de 2026](https://stellar.expert/explorer/testnet/tx/90bc0b60e01b93add84224ae5bd1c69737d35d4697fcb284825fb06e6a2f971d). Tras un reinicio de testnet hay que crearla otra vez.
- `$POOL`, `$GOVERNANCE`, `$REWARDS`, `$TREASURY` y `$ADAPTER` son los IDs de los contratos v2: ver [Dónde están los IDs](README.md#dónde-están-los-ids). `$PAGA` es cualquier cuenta que pague comisiones.
- El argumento de una función va como `--<nombre> <valor>` después de `--`. Un `BytesN<32>`, en hexadecimal.
- La firma del admin se hace en cuatro pasos, para que la clave no toque una máquina con red:
  1. construir la transacción;
  2. simularla para que lleve recursos y autorizaciones;
  3. firmarla en la máquina en frío, o con un Ledger;
  4. enviarla.

  El admin es la cuenta origen de la transacción: la firma del sobre cubre la autorización que pide el contrato.

```bash
# En la máquina con red: construir y simular
stellar contract invoke --id "$C" --source-account "$ADMIN" --network testnet --build-only \
  -- <función> <argumentos> > tx.xdr
stellar tx simulate --source-account "$ADMIN" --network testnet tx.xdr > tx.sim.xdr

# En la máquina en frío: firmar (o --sign-with-key <identidad> en lugar del Ledger)
stellar tx sign --sign-with-ledger --network testnet tx.sim.xdr > tx.firmada.xdr

# De vuelta en la máquina con red: enviar
stellar tx send --network testnet tx.firmada.xdr
```

Las lecturas se simulan, sin firmar ni enviar:

```bash
stellar contract invoke --id "$C" --source-account "$ADMIN" --network testnet --send=no -- config
```

Con `--send=no` la CLI solo simula. Sin esa opción, `stellar contract invoke` envía la transacción si la simulación dice que escribe, publica eventos o pide firmas (`--send` en su `--help`), y una lectura que trae una restauración escribe.

### (a) Rotar el operador

El operador está en tres contratos: el Pool, Governance y Rewards. Rotarlo son tres transacciones del admin.

**Antes:**

1. Anota el ledger actual (`stellar ledger latest --network testnet`): desde ahí se buscarán los eventos.
2. Lee `config` de los tres contratos y apunta el `operator` actual. Los demás campos no deben cambiar.
3. Ten lista la cuenta nueva, que no puede ser el admin: el contrato la rechazaría con `InvalidOperator` (113 en el Pool, 211 en Governance, 408 en Rewards).

**Rotar,** para `C` = `$POOL`, `$GOVERNANCE` y `$REWARDS`, con el procedimiento de cuatro pasos de arriba:

```bash
stellar contract invoke --id "$C" --source-account "$ADMIN" --network testnet --build-only \
  -- set_operator --new_operator "$NUEVO_OPERADOR" > tx.xdr
# después: tx simulate, tx sign y tx send, como arriba
```

**Después:**

1. `config` de los tres muestra el operador nuevo, y nada más ha cambiado.
2. Cada uno publicó `operator_set`, con el operador nuevo en los datos. El filtro es el `Symbol` `operator_set` en XDR base64:

   ```bash
   stellar events --id "$C" --start-ledger <ledger anotado> \
     --topic "AAAADwAAAAxvcGVyYXRvcl9zZXQ=" --network testnet --output json
   ```

3. El operador anterior ya no puede actuar. Una llamada suya falla:
   - con `Error(Auth, InvalidAction)` del host, en las funciones que piden la firma del operador guardado (`register_territory`, `register_merchant`, `register_reward`);
   - con `Unauthorized` (101 o 201), en las que reciben a quien llama (`deregister_merchant`, `deposit_idle_to_vault`, `redeem_from_vault`, `issue_credential`, `revoke_credential`).
4. El relayer tiene que firmar con la cuenta nueva. Hasta que lo haga, sus llamadas de operador fallan igual que las del operador anterior. El paso a paso está en [el manual del relayer](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md#runbook-rotar-la-cuenta-del-operador-v2).
5. Si sospechas que la cuenta anterior estaba comprometida, revisa las propuestas `Active` de los territorios sin admin propio creadas desde entonces, y quién las votó. Si las aprobaron credenciales que emitió esa cuenta, rotar no las para: ver [lo que rotar no para](#lo-que-rotar-no-para).
6. Comprueba que la cuenta anterior no sea admin de ningún territorio. Si lo es, nombra otro con `set_territory_admin`.

**Si se corta a mitad:**

- Cada `set_operator` es una transacción aparte, y entra entera o no entra.
- Si se cortó entre contratos, los que no se rotaron siguen con el operador anterior, que todavía puede actuar en ellos. Por ejemplo, sin rotar Governance sigue emitiendo credenciales.
- Lee `config` de los tres y repite `set_operator` donde falte. Repetirlo con el mismo operador nuevo está permitido: solo se rechaza al admin, y vuelve a publicar `operator_set`.
- Si no sabes si una transacción entró, lee `config` antes de repetirla.

### (b) Actualizar un contrato

Lo que significa: el contrato sigue en la misma dirección y con el mismo estado, pero lo ejecuta otro código. En el entorno de test solo se probó un Wasm que cambia `version()`: no se probó un cambio de interfaz ni de esquema de almacenamiento.

**Antes:**

1. Anota el ledger actual (`stellar ledger latest --network testnet`).
2. Lee `version` (hoy 2 en los cinco de v2, y 1 en `pocket`) y `config` del contrato.
3. Apunta el hash del Wasm que ejecuta hoy:

   ```bash
   stellar contract info hash --contract-id "$C" --network testnet
   ```

4. **Si el código nuevo cambia el porcentaje del aporte, en el Pool o en `pocket`, espera a que no quede ningún bolsillo por cobrar.** Quien pagó sin señal vio el 2 %, y lo que firmó dice si hay aporte, no cuánto. Tiene que haber pasado el `redeem_until` de todos los eventos `pocket_opened`. Con los plazos de la app son unas 72 horas desde el último. Para que no se abran más, quita del relayer la clave de los recibos: deja de darlos y sigue cobrando los sobres que ya hay.

**Pasos:**

1. **Compilar con `--locked`,** en el commit que se va a desplegar:

   ```bash
   cd contracts
   stellar contract build --locked --package <contrato> --out-dir target/wasm
   ```

   El Wasm que vale es el de `target/wasm/`, el optimizado. Con `--out-dir`, la CLI 30.0.1 copia el Wasm a esa carpeta y optimiza la copia; el de `target/wasm32v1-none/release/` queda sin optimizar, con otro tamaño y otro SHA-256 (`cmd/soroban-cli/src/commands/contract/build.rs`). Si la CLI se instaló sin la feature `additional-libs`, no optimiza: avisa "Optimization skipped" y el SHA-256 no coincidirá con el de CI.

2. **Comparar el SHA-256 con el del job `wasm` de CI** ("wasm (tamaño y SHA-256)", `.github/workflows/contracts.yml`) en el mismo commit:

   ```bash
   sha256sum target/wasm/<contrato>.wasm
   gh run list --workflow contracts.yml --commit <sha> --json databaseId,conclusion
   gh run download <databaseId> --name wasm --dir wasm-ci
   sha256sum wasm-ci/<contrato>.wasm
   ```

   El resumen de ese job también lista el SHA-256 de cada contrato. GitHub conserva artefactos y registros un tiempo limitado. Si no coinciden, no sigas.

   En b828ee0, la compilación local en Windows del Pool y del Treasury dio el mismo SHA-256 que el job `wasm` de CI (ejecución 48448955996). Los otros tres no se compararon. Es una observación, no una garantía de reproducibilidad: el proyecto solo la afirma de los Wasm "si el job `verify-build` lo comprueba" ([limits.md](../limits.md)), y ese job no mira esta compilación (nota siguiente).

   **Nota: no son los Wasm que despliega `deploy-testnet`.** Ese workflow:
   - compila con `contracts/scripts/build-wasm.sh`: `stellar contract build --locked --image <imagen de stellar-cli 30.0.1 fijada por digest> --out-dir wasm-out`;
   - dentro de la imagen se usa su toolchain, 1.100.1 según el comentario del script, y no el de `contracts/rust-toolchain.toml` (1.97.1), que es el del job `wasm`;
   - sus SHA-256 quedan en `manifest.json`, y `verify-build` (`.github/workflows/evidence.yml`) recompila con esa imagen y los compara.

   Del mismo commit salen bytes distintos. En d5edb8e, los cinco SHA-256 del job `wasm` (ejecución 49972147900) son distintos de los de `verify-build` (ejecución 49972147861). Por eso, el hash de un contrato recién desplegado se compara con `manifest.json`, y el de un `upgrade` hecho con este procedimiento, con el job `wasm`. Después de un `upgrade`, `manifest.json` sigue describiendo el despliegue, no el código nuevo.

3. **Subir el Wasm.** Lo puede pagar cualquier cuenta, no hace falta el admin:

   ```bash
   stellar contract upload --wasm target/wasm/<contrato>.wasm --source-account "$PAGA" --network testnet
   ```

   - Imprime el hash: tiene que ser el SHA-256 del paso 2.
   - Si ese Wasm ya está en la red, la CLI no lo vuelve a subir (código de `stellar contract upload` 30.0.1).
   - El Wasm subido nace con el TTL mínimo de la red, 7 días en testnet: conviene actualizar poco después.

4. **`upgrade`,** firmado por el admin con el procedimiento de cuatro pasos:

   ```bash
   stellar contract invoke --id "$C" --source-account "$ADMIN" --network testnet --build-only \
     -- upgrade --new_wasm_hash <hash del paso 3> > tx.xdr
   # después: tx simulate, tx sign y tx send, como arriba
   ```

5. **Comprobar `version()` y el evento `upgraded`:**
   - `stellar contract info hash --contract-id "$C" --network testnet` da el hash nuevo;
   - `version` da lo que diga el código nuevo;
   - `config` no cambió (CT-UPG-06);
   - el contrato publicó `upgraded` con el hash nuevo:

   ```bash
   stellar events --id "$C" --start-ledger <ledger anotado> \
     --topic "AAAADwAAAAh1cGdyYWRlZA==" --network testnet --output json
   ```

6. **Vigilar el TTL del Wasm nuevo.** En `pocket`, `upgrade` lo deja en el plazo máximo de la red, unos 180 días. En los cinco de v2 lo sube un paso de operador: queda con unos 14 días en testnet (240 589 ledgers si se actualizó en el mismo ledger de la subida; ver [keys.md](keys.md#upgrade-y-el-wasm-nuevo)). Cada llamada del admin o del operador le suma otro paso, y cada llamada de usuario un día, hasta 30.

   ```bash
   stellar ledger entry fetch contract-code --wasm-hash <hash> --network testnet --output json-formatted
   ```

   La respuesta trae `liveUntilLedgerSeq` y `latestLedger` (campos de `FullLedgerEntries` en `stellar-rpc-client` 30.0.0, que usa la CLI). Su diferencia es lo que le queda, en ledgers; un día son 17 280. Para alargarlo, lo puede pagar cualquier cuenta. Lo que cuesta está en [ttl.md](../ttl.md#cuánto-cuesta).

   ```bash
   stellar contract extend --wasm-hash <hash> --ledgers-to-extend <ledgers> \
     --source-account "$PAGA" --network testnet
   ```

   `check` de [`tools/ttl`](../../tools/ttl/README.md) vigila ese plazo y el de todo lo demás, pero exige que los contratos ejecuten el Wasm que dice su manifiesto: después de un `upgrade`, ese hash ya no coincide.

**Si se corta a mitad:**

- **Tras compilar o comparar:** nada ha tocado la red.
- **Tras subir y antes de `upgrade`:** el contrato sigue con el código anterior. El Wasm subido queda en la red y, si nadie lo extiende, se archiva a los 7 días; no afecta al contrato.
- **`upgrade` es una sola transacción:** o cambió el código y se publicó `upgraded`, o nada cambió. Si no sabes si entró, mira `stellar contract info hash --contract-id` antes de repetir.
- **Un hash que no se subió:** el host rechaza la llamada con `Error(Storage, MissingValue)`, y nada cambia (`ct_upg_a_wasm_that_was_never_uploaded_changes_nothing`).
- **Varios contratos:** cada `upgrade` es una transacción aparte. Si el proceso se corta entre uno y otro, conviven versiones distintas, y que sean compatibles entre sí no lo comprueba ningún test.
