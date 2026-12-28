# Modelo de amenazas de RAÍZ v2

**Solo testnet, sin auditoría de seguridad, no apto para dinero real.**

Este documento dice qué promete RAÍZ, qué test comprueba cada promesa y qué puede salir mal de todos modos. Cubre los contratos, la app y el relayer. Sirve a quien revisa la entrega y a quien tiene que decidir si confía en el sistema.

Nadie de fuera ha revisado el diseño ni el código. Si encuentras un fallo, [SECURITY.md](../SECURITY.md) dice cómo avisar en privado.

## En corto

- **Un pago firmado no se puede cambiar.** Nadie puede tocarle el comercio, el precio ni si lleva aporte, ni cobrarlo dos veces. Cuánto es el aporte también lo fija la firma, salvo en un pago firmado sin señal: ahí lo calcula el contrato al cobrar.
- **El fondo de un territorio solo paga propuestas aprobadas, pero aprueba quien tiene credencial.** Quien controle la cuenta del operador puede dar credenciales a direcciones suyas y, en unos tres días, llevarse el fondo de un territorio que no tenga admin propio.
- **Quien tenga la clave del admin puede cambiar todo lo anterior,** sin espera ni segunda firma.
- **Pagar no es privado.** El evento de RAÍZ no dice quién pagó. La transacción sí, y es pública para siempre.
- **El relayer no sabe quién lo llama.** Cualquiera puede registrar comercios falsos y gastar los cupos del día.
- **RAÍZ se fía de servicios ajenos:** el RPC, Horizon, el que envía las transacciones de las wallets passkey y el anchor. Si uno miente, la app no siempre lo nota, y quien usa una wallet passkey puede perder lo que tenga en ella.

## Qué se protege

| Qué | Qué pasa si se pierde | Dónde está |
|---|---|---|
| El fondo de cada territorio | El territorio pierde su dinero | En el Pool. Lo que esté invertido, en Blend, a nombre del adaptador |
| La wallet de una persona | Quien la tenga paga, propone y vota por ella | En su teléfono |
| La credencial de residente | Es un voto en su territorio | En Governance |
| La clave del admin | Quien la tenga cambia el código de los cinco contratos y el de `pocket` | En frío: nunca en CI ni en el relayer |
| La clave de la cuenta del operador | Quien la tenga registra comercios y, donde no hay admin propio, decide quién vota | En el servidor del relayer |
| Las llaves del operador | Cada una deja pedir al relayer una clase de operación | En el equipo de quien la usa |
| La clave de los recibos del pago diferido | Quien la tenga firma recibos de bolsillos que no existen, y un comercio sin señal los daría por buenos. No firma transacciones ni mueve dinero | En el servidor del relayer |

Quién paga a quién, dónde está un comercio y quién reside en un territorio no se protegen: son datos públicos. Cuáles son, dónde quedan y cuánto duran está en el [inventario de datos](data-inventory.md).

## Quién puede atacar

Cada apartado dice lo que esa persona o ese servicio puede hacer, y después lo que no.

### Cualquiera con internet

Puede:

- **Registrar comercios falsos,** con la dirección, el nombre y el sitio que quiera. También con el nombre de un comercio que ya existe. El relayer comprueba que el consentimiento esté en su lista, no que alguien lo aceptara.
- **Cobrar en lugar de un comercio cambiándole el código QR.** Antes de pagar, la app enseña el nombre y la categoría con que se registró quien cobra. Si tiene nombre, no enseña su dirección, y no avisa de que otro comercio se llame igual.
- **Dejar al relayer sin cupos hasta el día siguiente.** Con cinco direcciones IP se agota el USDC de prueba del día, y con dos, los registros de comercios. Vuelven a las 00:00 UTC. Pagar, proponer y votar no pasan por el relayer y siguen funcionando.
- **Impedir que una red canjee invitaciones.** Diez códigos inventados bloquean su IP hasta una hora, también para quien la comparta.
- **Saber quién reside en un territorio y qué votó.** Lo dice la cadena.

No puede dar una credencial sin un código válido, cambiar los datos de un comercio registrado, cambiar el pago de otra persona ni sacar dinero del fondo.

Los cupos del relayer y lo que no impiden están en [su modelo de amenazas](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/threat-model.md#abuso-qué-se-puede-hacer-y-qué-lo-acota).

### Quien tenga un código de invitación o una credencial

- **El código es al portador.** Quien lo tenga lo canjea para la dirección que quiera, y nadie comprueba que viva en el territorio. Esa credencial se puede revocar, pero los votos que ya dio siguen contando.
- **Un solo residente puede dejar a su territorio sin propuestas nuevas,** a fuerza de crear muchas. Con 398 la app ya no puede leer la lista, y con 5 449 no cabe ninguna más.

No puede votar dos veces ni votar en una propuesta anterior a su credencial. La excepción es el ledger en que se crea la propuesta, y solo la puede aprovechar quien emite las credenciales: está en los [límites de Governance](contracts/limits.md#governance).

### Quien tenga el teléfono de otra persona

Con el teléfono desbloqueado:

- **Si la wallet es de frase semilla, puede pagar, proponer y votar.** El bloqueo propio de la app viene apagado. Encendido, pide huella, rostro o PIN al abrir la app, al volver a ella y al confirmar un pago.
- **Si la wallet es de passkey, el teléfono pide huella, rostro o PIN en cada firma.**
- **Si hay dinero separado para pagar sin señal, puede pagar con él,** también con passkey: la huella se pide al separarlo, no en cada pago. No pasa del tope de cada pago ni del plazo. Con el bloqueo de la app encendido, sí la pide en cada uno.
- **Cerrar la sesión no lo borra todo.** Quedan la cuenta de depósito, con sus propias claves, y el identificador de la passkey con la dirección de su wallet. Con estos dos datos no se puede entrar ni firmar. Quedan también los pagos sin señal de todas las wallets que han pasado por el teléfono: quién pagó, a qué comercio, cuánto y cuándo. Cada uno solo le paga a su comercio. Qué guarda el teléfono, archivo por archivo, está en el [inventario](data-inventory.md#el-teléfono).

La app no vuelve a enseñar la frase semilla después de crearla. Al importar una, el teclado del teléfono ve las palabras. Contra un teléfono con root, la app no se defiende ni avisa.

### Quien controle la cuenta del operador

Es la cuenta con la que firma el relayer. Puede:

- **Llevarse el fondo de un territorio sin admin propio.** Da credenciales a direcciones suyas, propone pagarse el fondo, aprueba la propuesta con esos votos y la cobra a los tres días. Un test lo reproduce, con 11 credenciales suyas contra los 10 residentes: [`adv_role_rotating_the_operator_does_not_stop_a_vote_it_already_won`](../contracts/treasury/src/test/adv.rs). Cambiar de operador o revocar las credenciales después no lo para: [por qué](contracts/roles.md#lo-que-rotar-no-para).
- **Registrar territorios, comercios y premios falsos,** y dar de baja comercios buenos.
- **Cambiar a qué fondo va un aporte,** también el de un pago firmado que aún no ha entrado en la red. Le basta con dar de baja al comercio y registrarlo en otro territorio.

Quien entre además en la máquina del relayer puede leer su base, que no está cifrada. Qué hay en ella está en el [inventario](data-inventory.md#el-relayer).

No puede cambiar el código de los contratos, nombrar a otro operador, cambiar un pago, sacar dinero sin una propuesta aprobada ni dar credenciales donde hay un admin propio.

El primer punto solo se cierra nombrando un admin propio en cada territorio, que entonces tiene ese mismo poder en el suyo. La [auditoría](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md#auditoría) y la orden [`audit reconcile`](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md#conciliar-las-credenciales-v2) del relayer descubren una credencial que no salió de un código, pero cuando ya se emitió.

### Quien robe una llave del operador

Las llaves del operador firman peticiones al relayer, nunca transacciones. Hay tres clases, y cada una sirve para una cosa:

| Llave | Qué puede hacer quien la robe | Qué lo acota |
|---|---|---|
| `invites` | Crear códigos y canjearlos para direcciones suyas, donde no hay admin propio. Con votos suficientes llega al fondo por el mismo camino que la cuenta del operador | 20 canjes al día, entre todos. Al retirar la llave, sus códigos sin canjear dejan de valer. Las credenciales ya emitidas siguen |
| `credentials` | Revocar a los residentes de los territorios sin admin propio | No tiene cupo diario. Cada revocación queda en la auditoría. Una credencial nueva no vota en las propuestas que ya estaban |
| `registry` | Crear territorios y dar de baja comercios | No tiene cupo diario. Cada operación queda en la auditoría. El comercio se puede registrar otra vez; un territorio no se puede borrar |

Qué hacer si pasa: [si la llave del operador se compromete](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md#si-la-llave-del-operador-se-compromete).

### Quien tenga la clave del admin

Puede cambiar el código de los cinco contratos, y con él cualquier regla de este documento: quién mueve el fondo, cuánto es el aporte o qué hace falta para aprobar una propuesta. Puede cambiar también el de `pocket`, que guarda lo que haya en los bolsillos abiertos. Y nombra al operador y al admin de cada territorio. Nada en los contratos lo retrasa ni pide otra firma. Lo que puede, función por función, está en [contracts/roles.md](contracts/roles.md#lo-que-puede-el-admin).

Por eso esa clave se guarda en frío, y el relayer no arranca con ella (TM-V2-06). Un cambio de código publica el evento `upgraded`: se ve, pero después.

### El anchor de prueba

Puede quedarse con un depósito o entregar menos de lo que dijo. Ve la cuenta, el monto y todo lo que la persona escriba en su página, que se abre en el navegador.

No puede hacer que la app firme otra cosa que su reto de entrada, que la app comprueba antes de firmar. Tampoco llega a una wallet passkey: el depósito entra en una cuenta aparte, guardada en el teléfono. La app solo cambia ese dinero por su cuenta si el cambio entrega al menos el 97 %.

### El RPC y Horizon

La app y el relayer se creen lo que responden. Si uno miente, puede:

- **Enseñar datos falsos:** saldos, comercios, propuestas o recibos. También puede callar, o no enviar una transacción.
- **Conseguir que una wallet passkey firme otra operación.** La app se fía del RPC para preparar lo que firma la passkey. En un pago comprueba, justo antes de firmar, que sea lo que enseñó en pantalla, y si no lo es no firma. En lo demás no lo comprueba: votar, proponer, contar los votos, pedir que se pague una propuesta y canjear. Lo del pago se prueba con un RPC que miente; el resto solo se ha leído en el código.
- **Encarecer las transacciones de una wallet de frase semilla.** En esas wallets la app escribe la llamada y la firma, así que el RPC no puede cambiarla. Pero la app acepta la comisión de red que diga el RPC, sin tope.
- **Saber quién pregunta por qué.** Ve la IP del teléfono junto a las direcciones que consulta.

### Los demás servicios

- **El servicio que envía las transacciones de las wallets passkey** también las paga. Las ve todas, y puede no enviarlas o retrasarlas. No puede cambiar las que firma la passkey, porque la firma cubre la llamada. Al crear la wallet, en cambio, la app se fía de él y del RPC, y no comprueba después quién quedó como firmante. Si uno de los dos miente, otra persona puede controlar esa wallet.
- **El buscador de wallets passkey,** que viene con la biblioteca de las passkeys, no interviene. Cuando alguien vuelve a entrar, la app calcula la dirección de su wallet a partir de la passkey, sin preguntarle. Por eso no puede mandar a nadie a la wallet de otra persona, ni sabe quién entra.
- **GitHub** compila los contratos, la app y el relayer. Qué se puede comprobar, y qué sin fiarse de él, está en [deployment.md](deployment.md). Quien pueda escribir en `main` puede cambiar cómo se compila.
- **Mapbox** ve la zona que se mira en el mapa y las direcciones que se buscan. No interviene en los pagos.

## Qué se afirma y con qué test

Cada fila es una promesa y el test que la comprueba. El identificador, cuando lo hay, es el del plan del SOW 2 y está en el nombre del test. Un nombre acabado en `*` son todos los tests que empiezan así.

Un test demuestra lo que ejercita y nada más. Lo que se comprobó contra la red está en [EVIDENCE.md](../EVIDENCE.md).

### Los contratos

Los tests están en este repositorio, en `contracts/`. Corren en cada pull request, con [`contracts.yml`](../.github/workflows/contracts.yml), en el entorno de pruebas de Soroban y con un Blend simulado.

#### Pagos

| Id | Qué se afirma | Test |
|---|---|---|
| CT-PAY-01 | Con el aporte apagado, el comercio recibe el precio y no se mueve nada más | [`ct_pay_01_with_the_contribution_off_only_the_price_moves`](../contracts/pool/src/test.rs) |
| CT-PAY-02 | Con el aporte encendido, el comercio recibe el precio entero y el fondo recibe además el 2 %, redondeado hacia abajo | [`ct_pay_02_with_the_contribution_on_two_percent_goes_to_the_fund`](../contracts/pool/src/test.rs) |
| CT-PAY-03 | Con un precio de 1 a 49 stroops, el aporte se queda en cero y el pago vale igual | [`ct_pay_03_below_fifty_stroops_the_contribution_rounds_to_zero`](../contracts/pool/src/test.rs) |
| CT-PAY-04 | Lo que sale de quien paga es lo que reciben el comercio y el fondo, y ninguna otra cuenta cambia de saldo. La excepción es que pague o cobre el emisor del activo | [`ct_pay_04_generated_prices_conserve_every_balance`](../contracts/pool/src/test.rs), [`ct_pay_04_conservation_holds_at_the_edges_of_i128`](../contracts/pool/src/test.rs), [`adv_pay04_with_the_issuer_as_payer_or_merchant_the_sum_is_not_zero`](../contracts/pool/src/test/adv.rs) |
| CT-PAY-05 | La firma de quien paga cubre el comercio, el precio y si hay aporte. No cubre a qué territorio va | [`ct_pay_05_the_payer_signs_the_merchant_the_price_and_the_flag`](../contracts/pool/src/test.rs), [`adv_pay05_the_signature_does_not_fix_which_fund_gets_the_contribution`](../contracts/pool/src/test/adv.rs) |
| CT-PAY-06 | Esa firma autoriza dos transferencias exactas y ninguna más: el precio al comercio y el aporte al Pool | [`ct_pay_06_the_signature_covers_the_price_to_the_merchant_and_the_contribution_to_the_pool`](../contracts/pool/src/test.rs) |
| CT-PAY-07 | Una cuenta que es un contrato, como una wallet passkey, paga igual que las demás | [`ct_pay_07_a_contract_account_pays_like_any_payer`](../contracts/pool/src/test.rs) |
| CT-PAY-08 | Se rechazan un precio que no sea mayor que cero, un comercio dado de baja y un territorio que no existe | [`ct_pay_08_rejects_a_bad_price_a_removed_merchant_and_a_missing_territory`](../contracts/pool/src/test.rs) |
| CT-PAY-09 | RAÍZ no cobra comisión | [`ct_pay_09_there_is_no_fee`](../contracts/pool/src/test.rs) |
| — | Una firma paga una sola vez, aunque se reenvíe | [`adv_pay05_a_signature_pays_once_even_resent_or_inside_one_transaction`](../contracts/pool/src/test/adv.rs) |
| — | Ningún contrato de RAÍZ puede figurar como quien paga | [`adv_pay04_no_raiz_contract_can_be_the_payer`](../contracts/pool/src/test/adv.rs) |

#### Eventos y lo que se guarda de un pago

| Id | Qué se afirma | Test |
|---|---|---|
| CT-EVT-01 | El evento de un pago lleva el territorio, el comercio, el activo, el precio, el aporte y si estaba encendido. Nada más | [`ct_evt_01_payment_v2_has_the_topics_and_data_of_section_4`](../contracts/pool/src/test.rs) |
| CT-EVT-02 | En un pago, ningún evento de RAÍZ nombra a quien paga. Los del contrato del activo, sí | [`ct_evt_02_no_raiz_event_of_a_payment_names_the_payer_but_the_token_ones_do`](../contracts/pool/src/test.rs) |
| CT-EVT-03 a 07 y 10 a 18 | Cada uno de los demás eventos lleva exactamente los datos que dice la [referencia](contracts/reference.md) | Pool: [`ct_evt_0*`](../contracts/pool/src/test.rs). Rewards: [`ct_evt_10_*`](../contracts/rewards/src/test.rs). Adaptador: [`ct_evt_11_*`](../contracts/yield_adapter/src/test.rs). Treasury: [`ct_evt_12_*`](../contracts/treasury/src/test.rs). Governance: [`ct_evt_1*`](../contracts/governance/src/test.rs) |
| CT-REM-01 | El Pool no guarda quién pagó | [`ct_rem_01_the_pool_keeps_no_record_of_who_paid`](../contracts/pool/src/test.rs) |

No hay CT-EVT-08 ni 09. Los otros dos eventos, `operator_set` y `upgraded`, se comprueban en CT-ROLE-03 y en CT-UPG-01 a 05.

#### Comercios y territorios

| Id | Qué se afirma | Test |
|---|---|---|
| CT-MER-01 | No se registra un comercio sin consentimiento, con coordenadas imposibles o con un nombre de una letra o de más de 40 | [`ct_mer_01_rejects_zero_consent_bad_coordinates_and_bad_names`](../contracts/pool/src/test.rs) |
| CT-MER-02 | Registrar dos veces el mismo comercio o el mismo territorio da error y no cambia nada | [`ct_mer_02_registering_twice_is_an_error_and_changes_nothing`](../contracts/pool/src/test.rs) |
| CT-MER-03 | A un comercio lo dan de baja él mismo o el operador, y desde entonces no se le puede pagar | [`ct_mer_03_the_merchant_or_the_operator_deregister_and_then_it_cannot_be_paid`](../contracts/pool/src/test.rs) |
| CT-MER-04 | La lista de comercios se recorre por páginas, sin saltarse ninguno ni repetirlo | [`ct_mer_04_list_merchants_pages_without_gaps_or_repeats`](../contracts/pool/src/test.rs) |
| CT-TER-01 | El nombre de un territorio tiene de 2 a 40 caracteres | [`ct_ter_01_a_territory_name_has_two_to_forty_characters`](../contracts/pool/src/test.rs) |

#### Credenciales y votos

| Id | Qué se afirma | Test |
|---|---|---|
| CT-CRED-01 | Solo revoca una credencial quien puede emitirla en ese territorio: su admin propio si lo tiene y, si no, el operador | [`ct_cred_01_*`](../contracts/governance/src/test.rs) |
| CT-CRED-02 | Al revocar, la credencial desaparece y el censo baja en uno | [`ct_cred_02_after_revoking_there_is_no_credential_and_the_census_drops_by_one`](../contracts/governance/src/test.rs) |
| CT-CRED-03 | Después de revocarla, se puede emitir otra a la misma dirección o a una nueva | [`ct_cred_03_recovering_is_issuing_again_to_the_same_address_or_to_another`](../contracts/governance/src/test.rs) |
| CT-CRED-04 | Revocar no borra los votos ya dados | [`ct_cred_04_votes_cast_by_a_revoked_credential_still_count`](../contracts/governance/src/test.rs) |
| CT-CRED-05 | Emitir o revocar después de crear una propuesta no cambia el censo con el que se cuenta | [`ct_cred_05_*`](../contracts/governance/src/test.rs) |
| CT-CRED-06 | Una credencial emitida después de una propuesta no vota en ella | [`ct_cred_06_*`](../contracts/governance/src/test.rs) |
| CT-CRED-07 | Revocar y volver a emitir no da un segundo voto | [`ct_cred_07_*`](../contracts/governance/src/test.rs) |
| CT-CRED-08 | Revocar a quien no tiene credencial da error y no toca el censo | [`ct_cred_08_revoking_a_non_resident_is_an_error_and_keeps_the_census`](../contracts/governance/src/test.rs) |
| — | Una dirección vota una sola vez en cada propuesta, y sin credencial no vota | [`test_no_double_vote`](../contracts/governance/src/test.rs), [`test_vote_rejects_non_resident`](../contracts/governance/src/test.rs) |
| — | Una propuesta pasa si vota al menos el 30 % del censo y hay más votos a favor que en contra | [`test_tally_*`](../contracts/governance/src/test.rs) |

CT-CRED-06 y 07 valen desde el ledger siguiente al de la propuesta. En ese mismo ledger no, y lo fijan tres tests: [`limit_creation_ledger_*`](../contracts/governance/src/test.rs).

#### El fondo y los roles

| Id | Qué se afirma | Test |
|---|---|---|
| — | Solo el Treasury saca dinero del fondo. La firma del admin o la del operador no bastan | [`ct_role_01_only_the_treasury_withdraws`](../contracts/pool/src/test.rs), [`ct_role_02_nobody_takes_the_place_of_the_treasury`](../contracts/treasury/src/test.rs) |
| — | El Treasury solo paga una propuesta aprobada, y una sola vez | [`test_execute_rejects_unpassed_proposal`](../contracts/treasury/src/test.rs), [`test_double_execute_fails`](../contracts/treasury/src/test.rs) |
| — | Una propuesta que pide más de lo que tiene su territorio no se paga, y nada cambia | [`ct_err_02_an_error_from_the_pool_arrives_with_the_number_of_the_pool`](../contracts/treasury/src/test.rs) |
| — | Lo que un territorio tiene invertido no se puede sacar a nombre de otro | [`test_withdraw_rejects_cross_territory_raid`](../contracts/yield_adapter/src/test.rs), [`test_redeem_from_vault_rejects_cross_territory_raid_through_pool`](../contracts/pool/src/test.rs) |
| CT-ROLE-01 a 09 | Cada función solo la puede llamar quien le toca, y nombrar a otra persona no presta su rol. Qué test cubre cada función: [contracts/roles.md](contracts/roles.md#función-por-función) | `ct_role_*`, en [Pool](../contracts/pool/src/test.rs), [Governance](../contracts/governance/src/test.rs), [Treasury](../contracts/treasury/src/test.rs), [Rewards](../contracts/rewards/src/test.rs), [adaptador](../contracts/yield_adapter/src/test.rs) y [la biblioteca común](../contracts/raiz-common/src/test.rs) |

#### Despliegue, actualización y alquiler

| Id | Qué se afirma | Test |
|---|---|---|
| CT-CTOR-01 a 04 | El admin y las direcciones de los demás contratos se fijan al desplegar, y no se puede volver a hacer. El operador no puede ser el admin | `ct_ctor_*`, en los tests de cada contrato, y [`adv_ctor_the_constructor_cannot_be_called_after_deploy`](../contracts/pool/src/test/adv.rs) |
| CT-UPG-01 a 05 | Solo el admin cambia el código de un contrato: ni el operador, ni otra cuenta, ni una llamada sin firma. Lo que el contrato guarda sigue igual | [`ct_upg_01_pool`](../contracts/upgrade/tests/upgrade/main.rs), [`ct_upg_02_governance`](../contracts/upgrade/tests/upgrade/main.rs), [`ct_upg_03_treasury`](../contracts/upgrade/tests/upgrade/main.rs), [`ct_upg_04_rewards`](../contracts/upgrade/tests/upgrade/main.rs), [`ct_upg_05_yield_adapter`](../contracts/upgrade/tests/upgrade/main.rs) |
| CT-UPG-06 | Con los cinco actualizados, los roles y las direcciones son los mismos y los contratos siguen funcionando juntos | [`ct_upg_06_after_upgrading_the_five_references_and_roles_stay`](../contracts/upgrade/tests/upgrade/main.rs) |
| — | Un código que nadie subió a la red no cambia nada | [`ct_upg_a_wasm_that_was_never_uploaded_changes_nothing`](../contracts/upgrade/tests/upgrade/main.rs) |
| CT-TTL | Cada clase de dato se mantiene viva, o no, como dice la [tabla de claves](contracts/keys.md#clases-de-clave) | [`ct_ttl_pool_*`](../contracts/pool/src/test/ttl.rs), [`ct_ttl_governance_*`](../contracts/governance/src/test/ttl.rs), [`ct_ttl_treasury_*`](../contracts/treasury/src/test/ttl.rs), [`ct_ttl_rewards_*`](../contracts/rewards/src/test/ttl.rs), [`ct_ttl_yield_adapter_*`](../contracts/yield_adapter/src/test/ttl.rs) |
| CT-TTL-OP | Una llamada del admin o del operador alarga la vida de un contrato un paso como mucho, unos 7 días | [`ct_ttl_op_pool_*`](../contracts/pool/src/test/ttl.rs), [`ct_ttl_op_governance_*`](../contracts/governance/src/test/ttl.rs), [`ct_ttl_op_rewards_*`](../contracts/rewards/src/test/ttl.rs), [`ct_ttl_op_yield_adapter_*`](../contracts/yield_adapter/src/test/ttl.rs) |
| CT-TTL-USER | A quien paga o vota no le toca ese alquiler mientras al contrato le queden más de 29 días. Con 29 o menos, paga un día | [`ct_ttl_user_pool_*`](../contracts/pool/src/test/ttl.rs), [`ct_ttl_user_governance_*`](../contracts/governance/src/test/ttl.rs), [`ct_ttl_user_rewards_*`](../contracts/rewards/src/test/ttl.rs), [`ct_ttl_user_treasury_*`](../contracts/treasury/src/test/ttl.rs) |

#### Datos y errores

| Id | Qué se afirma | Test |
|---|---|---|
| CT-TYP-01 | Los datos viajan con los campos que dice la [referencia](contracts/reference.md), ni uno más | [`ct_typ_01_the_types_travel_with_exactly_the_fields_of_section_4`](../contracts/pool/src/test.rs) |
| CT-ERR-01 | Los errores de cada contrato tienen su propia serie de números | `ct_err_01_*`, en los tests de cada contrato |
| CT-ERR-02 | Un error del Pool llega con su número aunque pase por el Treasury | [`ct_err_02_an_error_from_the_pool_arrives_with_the_number_of_the_pool`](../contracts/treasury/src/test.rs) |
| CT-ADDR-01 y 02 | Donde tiene que ir un contrato no se acepta una cuenta | [`ct_addr_*`](../contracts/raiz-common/src/test.rs) |
| — | Los ejemplos con los que se prueban la app y el relayer son los que producen los contratos | [`payment_v2_json`](../contracts/vectors/tests/vectors/main.rs), [`events_json`](../contracts/vectors/tests/vectors/main.rs), [`errors_json`](../contracts/vectors/tests/vectors/main.rs) |

### La app

Los tests están en este repositorio, en `android/app/src/test/`. Corren en cada pull request que toca la app, con [`android.yml`](../.github/workflows/android.yml), y ninguno usa un teléfono ni la red.

#### Lo que sale del teléfono

| Qué se afirma | Test | Qué no mira |
|---|---|---|
| Ni el relayer ni los contratos reciben la posición de un comercio con más precisión que la milésima de grado | [`tocandoElMapaNadaSaleNiQuedaConMasDeTresDecimales`](../android/app/src/test/java/com/raiz/app/privacy/CoordinatePrecisionTest.kt), [`buscandoUnaDireccionNadaSaleNiQuedaConMasDeTresDecimales`](../android/app/src/test/java/com/raiz/app/privacy/CoordinatePrecisionTest.kt) | Lo que recibe Mapbox |
| Si el comercio no da un nombre, la petición no lleva ese campo | [`conElCampoVacioElCuerpoNoLlevaNombre`](../android/app/src/test/java/com/raiz/app/privacy/EmptyNameTest.kt) | — |
| Ningún evento de RAÍZ nombra a quien paga | [`losEventosDeRaizNoLlevanAlPagador`](../android/app/src/test/java/com/raiz/app/privacy/PayerInEventsTest.kt) | La transacción y los eventos del activo, que sí lo nombran. Tampoco los contratos desplegados: usa sus eventos de ejemplo |
| Al relayer solo van los datos de cada ruta, y al RPC, la llamada. La app no lee identificadores del teléfono | [`alRelayerSoloVanLasCabecerasYLosCamposDeCadaRuta`](../android/app/src/test/java/com/raiz/app/privacy/DeviceIdentifiersTest.kt), [`alRpcSoloVaLaLlamadaDeLaApp`](../android/app/src/test/java/com/raiz/app/privacy/DeviceIdentifiersTest.kt), [`elCodigoNoLeeIdentificadoresDelAparato`](../android/app/src/test/java/com/raiz/app/privacy/DeviceIdentifiersTest.kt) | La IP, las peticiones a Horizon y al anchor, y lo que mandan las bibliotecas de terceros |
| El log de la app no lleva direcciones enteras. De un fallo con passkey quedan el motivo y poco más: ni quién paga, ni su bolsillo | [`ningunaLineaDelRegistroEscribeUnaDireccionEntera`](../android/app/src/test/java/com/raiz/app/privacy/LogAddressesTest.kt), [`losFallosDelKitNoSeEscribenTalCual`](../android/app/src/test/java/com/raiz/app/privacy/LogAddressesTest.kt), [`whatTheKitSaysReachesTheLogWithoutWhoPaysNorTheirPocket`](../android/app/src/test/java/com/raiz/app/data/stellar/KitOutcomesTest.kt) | Una dirección dentro del mensaje de otro error |
| El QR de un pago sin señal, y lo que la app le manda al relayer, llevan el identificador del bolsillo y no la cuenta de quien paga. Tampoco un nombre: la app no pide el de quien paga, y el del comercio se queda en el teléfono | [`con passkey, el QR y lo que se envia llevan pocket_id y no la cuenta ni el nombre`](../android/app/src/test/java/com/raiz/app/privacy/EnvelopePrivacyTest.kt), [`con frase semilla, el QR y lo que se envia llevan pocket_id y no la cuenta ni el nombre`](../android/app/src/test/java/com/raiz/app/privacy/EnvelopePrivacyTest.kt) | Con ese identificador, cualquiera busca en la red quién abrió el bolsillo. A la red, la app le pregunta aparte si la cuenta abierta es de un comercio. Tampoco mira los certificados de un teléfono de verdad |
| La app pide los permisos y tiene los servicios que se declaran, desde fuera solo se abre su pantalla principal, y sus datos no se copian a otro teléfono | [`los permisos y servicios son estos y ninguno mas`](../android/app/src/test/java/com/raiz/app/privacy/ManifestTest.kt), [`desde fuera solo se abre la pantalla principal`](../android/app/src/test/java/com/raiz/app/privacy/ManifestTest.kt), [`sus datos no se copian a otro telefono y solo cree a las autoridades de Android`](../android/app/src/test/java/com/raiz/app/privacy/ManifestTest.kt) | El manifiesto del APK del Release: el test mira el de desarrollo |
| La app no busca en la red los pagos a comercios de una persona | [`noPathOfTheWalletProfileOrCobrosAsksForEventsFilteredByThePayer`](../android/app/src/test/java/com/raiz/app/privacy/PayerHistoryQueriesTest.kt) | A Horizon sí le pide los demás pagos de la cuenta. En el pago sin señal, lee quién abrió un bolsillo para saber si es suyo, y pide los cobros de un bolsillo en un solo comercio |
| No se envía nada sin aceptar el consentimiento, y se envía el hash del texto que se enseñó | [`sinAceptarElConsentimientoNoSeAvanzaNiSeEnviaNada`](../android/app/src/test/java/com/raiz/app/ui/become_merchant/BecomeMerchantViewModelTest.kt), [`elHashQueMandaLaAppEsElDelManifiesto`](../android/app/src/test/java/com/raiz/app/data/consent/MerchantConsentTest.kt), [`unTextoQueNoCasaConElManifiestoNoSeMuestra`](../android/app/src/test/java/com/raiz/app/data/consent/MerchantConsentTest.kt) | Quién lo acepta. Y no protege de una petición hecha sin la app |
| El código de invitación no queda en el log ni en lo que la pantalla guarda | [`el codigo no llega al registro, ni al estado guardado, ni al texto del estado`](../android/app/src/test/java/com/raiz/app/ui/invite/RedeemInviteViewModelTest.kt), [`redeemInviteNoEscribeElCodigoEnElRegistro`](../android/app/src/test/java/com/raiz/app/data/relayer/RelayerClientTest.kt) | — |

#### Lo que se firma

| Qué se afirma | Test | Qué no mira |
|---|---|---|
| En el pago con señal, el aporte que se ve es el que calcula el contrato, el que se firma y el que dice el recibo. Se prueba encendido, apagado y redondeado a cero, con los dos tipos de wallet | [`accountWalletContribution*`](../android/app/src/test/java/com/raiz/app/ui/pay/ContributionBindingTest.kt), [`passkeyWalletContribution*`](../android/app/src/test/java/com/raiz/app/ui/pay/ContributionBindingTest.kt), [`aContributionComputedInTheAppIsCaught`](../android/app/src/test/java/com/raiz/app/ui/pay/ContributionBindingTest.kt) | Un pago en la red: usa los ejemplos que producen los contratos |
| Si el contrato cambia lo que cobra entre que la app enseña el total y la persona paga, no se firma nada: hay que ver el total nuevo. Vale para los dos tipos de wallet | [`ifTheNetworkAsksForAnythingElseNothingIsSigned`](../android/app/src/test/java/com/raiz/app/data/chain/SorobanContractInvokerTest.kt), [`si la red pide otra cosa no se pide la passkey, y no sale nada`](../android/app/src/test/java/com/raiz/app/data/stellar/KitSmartAccountCallerTest.kt), [`lo mismo dos veces no sale`](../android/app/src/test/java/com/raiz/app/data/stellar/KitSmartAccountCallerTest.kt), [`si la red no pide la firma de la wallet, el pago no se da por hecho`](../android/app/src/test/java/com/raiz/app/data/stellar/KitSmartAccountCallerTest.kt), [`ifTheTotalChangedNothingIsPaidAndTheNewOneHasToBeSeenFirst`](../android/app/src/test/java/com/raiz/app/ui/pay/PayViewModelTest.kt) | Las demás operaciones de una wallet passkey, salvo separar dinero, que se compara igual |
| La app solo calcula el aporte para enseñarlo en un pago sin señal, y su cuenta da lo que cobró el contrato, también cuando hay que redondear | [`el aporte es el de los vectores del contrato`](../android/app/src/test/java/com/raiz/app/data/pocket/ContributionTest.kt), [`solo calcula el aporte el pago sin señal`](../android/app/src/test/java/com/raiz/app/data/pocket/ContributionTest.kt) | Que el admin cambie el porcentaje mientras el teléfono está sin señal. Tampoco una cuenta escrita a mano en otra pantalla |
| Una wallet passkey no usa nunca la clave de la frase semilla | [`una wallet passkey es su smart account y nunca pide la clave de la frase semilla`](../android/app/src/test/java/com/raiz/app/data/wallet/DeviceSignerWalletTest.kt), [`una wallet passkey sin su kit o con el de otra cuenta no escribe nada`](../android/app/src/test/java/com/raiz/app/data/wallet/DeviceSignerWalletTest.kt), [`aPasskeyWalletWithoutTheKitOfItsAccountUsesNoKey`](../android/app/src/test/java/com/raiz/app/ui/pay/PayViewModelTest.kt) | Qué autorizaciones firma la passkey |
| Sin un despliegue de v2 en la app, ninguna operación llega a la red | [`withoutADeploymentNothingReachesTheNetwork`](../android/app/src/test/java/com/raiz/app/data/chain/SorobanContractInvokerTest.kt) | — |

#### El pago sin señal

| Qué se afirma | Test | Qué no mira |
|---|---|---|
| Lo que el disco no confirma no se da por guardado, y lo que no se entiende no se borra ni se pisa | [`si el disco falla no dice que guardo`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketStoreTest.kt), [`lo que el disco no confirmo no aparece despues`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketStoreTest.kt), [`lo que no se entiende no se da por vacio, ni se pisa`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketStoreTest.kt) | Que se desinstale la app con algo por cobrar |
| Un teléfono no acepta dos pagos de la misma llave, aunque cambie de wallet o se reinicie | [`una llave ya vista no se acepta otra vez, ni con otra wallet ni tras reiniciar`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketStoreTest.kt), [`la misma llave no se acepta dos veces`](../android/app/src/test/java/com/raiz/app/data/pocket/OfflineReaderPhoneTest.kt) | Otro teléfono: sin señal no se pueden avisar |
| Una llave firma un solo pago. Se guarda qué se va a firmar antes de firmarlo, y se firma lo guardado | [`una llave no firma dos pagos distintos`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSignerTest.kt), [`se firma lo que hay guardado, y solo si es lo que traia la pantalla`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSignerTest.kt), [`P-256, solo para firmar, un uso, el reto del bolsillo y sin StrongBox`](../android/app/src/test/java/com/raiz/app/data/pocket/KeySpecTest.kt) | Que el teléfono cumpla: [`aSecondSignatureWithTheSameKeyFails`](../android/app/src/androidTest/java/com/raiz/app/data/pocket/SecondSignatureTest.kt) lo prueba en cada modelo, a mano |
| Si la app se cierra entre firmar y guardar, el pago se da por perdido, y no se firma otro en su lugar | [`si la app se cierra entre firmar y guardar, el pago se da por perdido`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSignerTest.kt), [`abrir la app no firma nada, y un pago sin terminar aparta su llave`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSignerTest.kt), [`un pago a medias cuya llave ya no esta se ve tambien sin señal`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketSyncTest.kt) | — |
| En un teléfono que no puede tener llaves así no se separa dinero | [`sin Android 12 o con un almacen de llaves viejo no se ofrece`](../android/app/src/test/java/com/raiz/app/data/pocket/KeyPrecheckTest.kt), [`una llave de software o sin limite de usos no vale`](../android/app/src/test/java/com/raiz/app/data/pocket/KeyPrecheckTest.kt) | Un teléfono que mienta. Quien lo comprueba es el operador, con la atestación |
| Las llaves se borran cuando ya no pueden pagar nada, con el ledger de la red y nunca con una estimación | [`sin saber si se abrio no se borra ninguna llave, hasta que pasa el ultimo plazo`](../android/app/src/test/java/com/raiz/app/data/pocket/KeyCleanupTest.kt), [`con el ledger que da la red se borran las llaves que ya no sirven, y sin el no`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketSyncTest.kt) | — |
| Sin saber por qué ledger va la red no se acepta nada, y la estimación va siempre por delante | [`sin estimacion no se acepta`](../android/app/src/test/java/com/raiz/app/data/pocket/OfflineReaderPhoneTest.kt), [`redondea hacia arriba y suma doce`](../android/app/src/test/java/com/raiz/app/data/pocket/LedgerClockTest.kt), [`tras un reinicio no hay estimacion, aunque el reloj ya vaya por delante`](../android/app/src/test/java/com/raiz/app/data/pocket/LedgerClockTest.kt) | Un servidor que vaya más de un minuto atrasado |
| Un pago está cobrado cuando lo dicen el contrato y la transacción, y no cuando lo dice el relayer | [`sin el pago en el contrato no hay cobro, aunque la transaccion exista`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeTrackerTest.kt), [`el relayer dice pagado y la red no, y no es cobrado`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSettlerTest.kt), [`el hash de otra transaccion no es el del cobro`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSettlerTest.kt) | Que mienta el servidor de la red |
| Si la app se cierra a mitad de un cobro, no lo repite: antes de enviar lee el bolsillo | [`si la app muere entre enviar y anotar, no cobra dos veces`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSettlerTest.kt), [`antes de cambiar de camino se lee el bolsillo`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSettlerTest.kt) | — |
| El cobro con la app cerrada espera a que haya señal y sigue pedido tras reiniciar | [`espera a que haya señal, y sigue pedido tras reiniciar`](../android/app/src/test/java/com/raiz/app/data/pocket/SettleSchedulerTest.kt) | Que el teléfono lo haga a tiempo: eso se ve en uno de verdad |
| Se separa una sola vez lo que se enseñó, y solo si después va a servir para pagar | [`si despues no serviria para pagar, no se separa nada`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketOpenerTest.kt), [`antes de mandarlo ya esta guardado, y solo se firma lo que se enseño`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketOpenerTest.kt), [`una apertura sin respuesta se repite con los mismos datos, y se separa una vez`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketOpenerTest.kt) | Que el relayer dé por buenas las llaves de ese teléfono: se sabe después de separar |
| Una apertura o un reembolso sin respuesta no se dan por hechos ni por perdidos hasta que lo diga la red | [`una apertura dudosa se da por hecha o se olvida segun lo que diga la red`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketKeeperTest.kt), [`si entro y no se pudo anotar, el bolsillo no se olvida`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketOpenerTest.kt), [`un reembolso sin respuesta no se da por hecho, y lo dice la red despues`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketKeeperTest.kt) | Que mienta el servidor de la red |
| Sin señal se firman el comercio, el monto y la elección que enseña la pantalla, y no hay QR si el sobre firmado no está en el disco | [`el comercio, el monto y el interruptor que se firman son los de la pantalla`](../android/app/src/test/java/com/raiz/app/ui/pocket/OfflinePayViewModelTest.kt), [`sin aporte, el sobre firma 00`](../android/app/src/test/java/com/raiz/app/ui/pocket/OfflinePayViewModelTest.kt), [`el QR solo aparece con el sobre en disco`](../android/app/src/test/java/com/raiz/app/ui/pocket/OfflinePayViewModelTest.kt) | Una app modificada |
| Un pago con aporte no se firma si la app sabe que los contratos ya cobran otro | [`si el aporte cambia despues de apartar la llave, no se firma con el`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeSignerTest.kt), [`si el aporte cambia, no se firma con aporte hasta que vuelva a ser el de antes`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketKeeperTest.kt) | Que el cambio sea posterior a la última vez que hubo señal |
| La app no promete dinero de más: lo prometido a un comercio no se cuenta como suyo hasta que lo diga la red, y el reembolso no se ofrece antes de tiempo | [`que pase el plazo no devuelve lo prometido, hasta que lo diga la red`](../android/app/src/test/java/com/raiz/app/data/pocket/OfflineMoneyTest.kt), [`recuperar se ofrece con el reloj que va por detras`](../android/app/src/test/java/com/raiz/app/ui/pocket/PocketTimesTest.kt) | Que la red vaya más despacio que un ledger cada 5 segundos. Entonces se ofrece antes, y el contrato dice que no |
| Cuando ya no se puede cobrar un pago, la app deja de enseñar su QR | [`cuando ya no lo puede cobrar nadie, el QR deja de enseñarse`](../android/app/src/test/java/com/raiz/app/ui/pocket/EnvelopeViewModelTest.kt) | Una foto del QR hecha antes. El contrato la rechaza |
| Si un pago con señal pudo salir, no se ofrece pagar otra vez sin señal | [`tras un pago pendiente no se ofrece pagar sin señal`](../android/app/src/test/java/com/raiz/app/ui/pay/PayOfflineOfferTest.kt), [`tras confirmar, un fallo de red no lo ofrece`](../android/app/src/test/java/com/raiz/app/ui/pay/PayOfflineOfferTest.kt) | Que la persona pague dos veces por su cuenta |
| A quien paga, un pago le sale como cobrado solo con su transacción, y con las cifras del contrato | [`cada estado de un pago tiene su etiqueta y su texto`](../android/app/src/test/java/com/raiz/app/ui/pocket/PocketTextsTest.kt), [`al cobrarse aparecen las cifras del contrato, y si el aporte es otro se dice`](../android/app/src/test/java/com/raiz/app/ui/pocket/EnvelopeViewModelTest.kt) | Que mienta el servidor de la red |
| Sin señal, un pago malo se rechaza y se dice por qué. Con señal manda la red | [`sin señal cada pago malo se rechaza por su motivo`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt), [`con señal manda la red, y el plazo es el del bolsillo`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt), [`cada uno de los once motivos tiene su texto`](../android/app/src/test/java/com/raiz/app/ui/cobros/CollectTextsTest.kt) | Un pago bueno que ya aceptó otro teléfono sin señal |
| Solo acepta pagos sin señal un teléfono al que la red ya dijo que su cuenta es de un comercio y puede cobrar. Se le pregunta al abrir la app con señal, al volver la señal, con cada pago que se escanea con ella y cuando un cobro falla por la cuenta | [`una cuenta que la red no ha confirmado como comercio no acepta pagos sin señal`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt), [`con señal se pregunta cada vez si la cuenta puede cobrar`](../android/app/src/test/java/com/raiz/app/data/pocket/EnvelopeReceiverTest.kt), [`si la red dice que ya no puede cobrar, lo guardado no vale`](../android/app/src/test/java/com/raiz/app/data/pocket/MerchantCheckTest.kt), [`si un cobro falla por la cuenta, despues no se acepta otro sin señal`](../android/app/src/test/java/com/raiz/app/data/pocket/MerchantCheckTest.kt) | Que lo den de baja después de la última pregunta |
| Hasta que la persona confirma el monto no se guarda nada. Al aceptar se anota la llave antes de cobrar, también con señal | [`sin confirmar no se guarda, y al confirmar se guarda lo que se veia`](../android/app/src/test/java/com/raiz/app/ui/cobros/ReceiveEnvelopeViewModelTest.kt), [`con señal tambien se anota la llave antes de enviar`](../android/app/src/test/java/com/raiz/app/ui/cobros/ReceiveEnvelopeViewModelTest.kt) | Que la persona compare el monto con el de la venta |
| Al comercio, lo que falta por cobrar se le enseña como una promesa. No se suma con las ventas, y al cobrarse sale una sola vez | [`antes de aceptar se ve que es una promesa, y hasta cuando se puede cobrar`](../android/app/src/test/java/com/raiz/app/ui/cobros/CollectScreensTest.kt), [`lo pendiente no suma en ventas`](../android/app/src/test/java/com/raiz/app/ui/cobros/CollectScreensTest.kt), [`resultado desconocido que ya esta en ventas no suma dos veces`](../android/app/src/test/java/com/raiz/app/ui/cobros/EnvelopeInboxTest.kt) | — |
| Al comercio, un pago le sale como cobrado solo con su transacción | [`enviado y sin respuesta no es cobrado ni fallido`](../android/app/src/test/java/com/raiz/app/ui/cobros/PromiseViewModelTest.kt), [`pagado sin su transaccion no dice cobrado`](../android/app/src/test/java/com/raiz/app/ui/cobros/CollectScreensTest.kt), [`enviado para otro no dice cobrado`](../android/app/src/test/java/com/raiz/app/ui/cobros/CollectScreensTest.kt) | Que mienta el servidor de la red |
| Si el relayer no contesta o no puede, el comercio lo ve, el pago no se da por cobrado ni por perdido, y se propone otro teléfono solo si puede servir | [`si el servicio no contesta se dice desde el primer intento, y se sigue diciendo`](../android/app/src/test/java/com/raiz/app/ui/cobros/PromiseViewModelTest.kt), [`se propone otro telefono solo cuando puede servir`](../android/app/src/test/java/com/raiz/app/ui/cobros/CollectTextsTest.kt) | Que haya otro camino para una wallet con passkey: fuera de la app, cualquier cuenta con XLM |
| Quien ayuda a cobrar el pago de otro comercio ve a quién le llega, y no se lo guarda | [`el pago de otro comercio se cobra para el, sin guardarlo aqui`](../android/app/src/test/java/com/raiz/app/ui/cobros/ReceiveEnvelopeViewModelTest.kt), [`antes de ayudar se ve a quien le llega el dinero`](../android/app/src/test/java/com/raiz/app/ui/cobros/CollectScreensTest.kt) | — |

#### La wallet y los recibos

| Qué se afirma | Test | Qué no mira |
|---|---|---|
| Las pantallas que enseñan la frase semilla no salen en las capturas | [`everyScreenWithTheSeedPhraseIsHiddenFromCaptures`](../android/app/src/test/java/com/raiz/app/ui/welcome/SeedPhraseScreensTest.kt) | El resultado en un teléfono: lee el código de las pantallas |
| Un error al importar no repite la frase | [`elErrorNoRepiteLaFrase`](../android/app/src/test/java/com/raiz/app/data/stellar/SeedPhraseTest.kt) | — |
| Si el teléfono no guarda la wallet passkey, la app pide la passkey y entra en la wallet que sale de ella. Si no existe, dice que no hay cuenta | [`en una app recien instalada se pide la passkey, vale cualquiera de RAIZ y se entra a su wallet`](../android/app/src/test/java/com/raiz/app/data/stellar/PasskeySignInTest.kt), [`una passkey sin wallet lo dice`](../android/app/src/test/java/com/raiz/app/data/stellar/PasskeySignInTest.kt) | El selector de un teléfono: lo simula. Tampoco mira quién controla la wallet |
| Al volver a entrar, la app no pregunta a ningún buscador de wallets | [`no se pregunta a ningun buscador de wallets`](../android/app/src/test/java/com/raiz/app/data/stellar/PasskeySignInTest.kt) | — |
| Las reglas de copia de Android dejan fuera los cuatro archivos cifrados y `raiz_ledger` | [`ninguna copia lleva los archivos cifrados`](../android/app/src/test/java/com/raiz/app/privacy/BackupRulesTest.kt) | Si cada fabricante respeta esas reglas |
| Cada wallet solo ve sus recibos | [`eachAddressOnlySeesItsOwnReceipts`](../android/app/src/test/java/com/raiz/app/data/receipts/ReceiptJournalTest.kt) | — |

#### El depósito con el anchor

| Qué se afirma | Test | Qué no mira |
|---|---|---|
| La app no habla con un anchor sin TLS ni firma un reto que no venga de él | [`loadInfoRechazaEndpointsSinTls`](../android/app/src/test/java/com/raiz/app/data/anchor/AnchorClientTest.kt), [`unChallengeFirmadoPorOtroNoSeFirmaYAvisaQueNoEsDeFiar`](../android/app/src/test/java/com/raiz/app/data/anchor/AnchorClientTest.kt) | Una entrada que sale bien: hace falta un reto firmado por el anchor |
| La app no cambia sola el dinero si el cambio entrega menos del 97 % | [`meetsAutoConvertGuard pasa justo en el 97 por ciento`](../android/app/src/test/java/com/raiz/app/data/stellar/SwapMathTest.kt), [`autoDestMin nunca baja del 97 por ciento de lo enviado`](../android/app/src/test/java/com/raiz/app/data/stellar/SwapMathTest.kt) | El envío del cambio |
| Lo que llega a la cuenta de depósito solo se reenvía a la wallet passkey de ese teléfono | [`isValidForwardDestination exige el smart account guardado en el dispositivo`](../android/app/src/test/java/com/raiz/app/data/stellar/DepositPlanTest.kt) | El reenvío |

Además, cada APK que se publica pasa por ocho comprobaciones, entre ellas que no lleve claves privadas: [release.md](release.md#el-apk-android-release-y-verify-apk).

### El relayer

Los tests están en [su repositorio](https://github.com/JuanWimmin/raiz-relayer), y cada uno lleva en el nombre el identificador de lo que prueba. Corren en cada push. Un informe falla si una afirmación no tiene ningún test que pase.

Esta tabla es una copia. Qué quiere decir cada afirmación y hasta dónde llega está en [su modelo de amenazas](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/threat-model.md#afirmaciones).

<!-- Desde aquí escribe scripts/pin_relayer_docs.py: no se edita a mano. -->

Son 53, de la versión 0.6.0 (`v0.6.0`, commit `f68d3a1`).

| Id | Qué se afirma | Archivos de test |
|---|---|---|
| TM-INV-01 | Un código ya canjeado se rechaza y hubo una sola emisión | [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts), [`test/invites/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/store.test.ts) |
| TM-INV-02 | Un código revocado se rechaza | [`test/adversarial/canje.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/canje.test.ts), [`test/cli/invites.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/cli/invites.test.ts), [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts), [`test/invites/redeemV2.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeemV2.test.ts), [`test/invites/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/store.test.ts), [`test/operator/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/routes.test.ts) |
| TM-INV-03 | Un código vencido se rechaza | [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts) |
| TM-INV-04 | Un código mal formado se rechaza sin buscarlo en la base | [`test/adversarial/canje.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/canje.test.ts), [`test/invites/code.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/code.test.ts), [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts) |
| TM-INV-05 | Un código bien formado pero inexistente se rechaza | [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts) |
| TM-INV-06 | Canjes concurrentes del mismo código: exactamente una emisión | [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts), [`test/invites/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/store.test.ts) |
| TM-INV-07 | Tras N fallos desde una IP en una ventana de una hora responde 429 con `Retry-After` hasta que la ventana termina o dan las 00:00 UTC; los canjes exitosos no gastan ese cupo | [`test/adversarial/operador.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/operador.test.ts), [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts), [`test/rateLimit.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/rateLimit.test.ts), [`test/submit.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/submit.test.ts) |
| TM-INV-08 | Emisión, revocación, canje, liberación y rechazo de un código existente dejan un evento encadenado; alterar una fila rompe la verificación; la tabla no admite `UPDATE` ni `DELETE` | [`test/adversarial/operador.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/operador.test.ts), [`test/audit/log.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/audit/log.test.ts), [`test/cli/audit.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/cli/audit.test.ts), [`test/db/migrate.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/db/migrate.test.ts), [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts), [`test/invites/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/store.test.ts), [`test/operator/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/routes.test.ts) |
| TM-INV-09 | Ningún código en texto plano en reposo: base, WAL, respaldo y logs | [`test/db/migrate.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/db/migrate.test.ts), [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts), [`test/invites/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/store.test.ts) |
| TM-INV-10 | Los códigos emitidos con una llave retirada se rechazan | [`test/adversarial/canje.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/canje.test.ts), [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts) |
| TM-INV-11 | El endpoint anónimo ya no emite credenciales, con o sin llaves de operador configuradas | [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts), [`test/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/routes.test.ts) |
| TM-INV-12 | La API de emisión no recibe ni devuelve códigos, solo hashes | [`test/cli/invites.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/cli/invites.test.ts), [`test/cli/invitesHttp.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/cli/invitesHttp.test.ts), [`test/operator/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/routes.test.ts) |
| TM-OP-01 | Sin firma, con firma inválida o con llave desconocida: 401 | [`test/cli/invites.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/cli/invites.test.ts), [`test/operator/auth.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/auth.test.ts), [`test/operator/merchants.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/merchants.test.ts), [`test/operator/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/routes.test.ts), [`test/operator/territories.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/territories.test.ts) |
| TM-OP-02 | Un nonce repetido o un timestamp fuera de ventana se rechazan | [`test/maintenance.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/maintenance.test.ts), [`test/operator/auth.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/auth.test.ts), [`test/operator/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/routes.test.ts), [`test/operator/territories.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/territories.test.ts) |
| TM-OP-03 | Una firma válida para otra audiencia, otra ruta u otro cuerpo se rechaza | [`test/adversarial/operador.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/operador.test.ts), [`test/cli/invitesHttp.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/cli/invitesHttp.test.ts), [`test/operator/auth.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/auth.test.ts), [`test/operator/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/routes.test.ts) |
| TM-OP-04 | Una llave retirada no emite ni revoca, y no puede reactivarse por configuración | [`test/operator/auth.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/auth.test.ts), [`test/operator/keys.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/keys.test.ts), [`test/operator/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/routes.test.ts) |
| TM-DUR-01 | Migración: de vacío a la última versión; repetirla no cambia nada; un checksum alterado se detecta; una base de versión anterior migra con sus filas | [`test/db/migrate.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/db/migrate.test.ts) |
| TM-DUR-02 | Cupos, idempotencia, diario, invitaciones y cursor sobreviven a un reinicio, incluido un `SIGKILL` real del proceso | [`test/durability.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/durability.test.ts), [`test/events/durability.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/durability.test.ts), [`test/events/indexer.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/indexer.test.ts), [`test/events/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/store.test.ts), [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts), [`test/journal/requests.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/requests.test.ts), [`test/journal/sigkill.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/sigkill.test.ts), [`test/journal/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/store.test.ts) |
| TM-DUR-03 | Matriz de puntos de caída: como mucho una aplicación en cadena por tarea, y el reintento con la misma llave devuelve lo que pasó en la cadena | [`test/journal/crashMatrix.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/crashMatrix.test.ts), [`test/journal/requests.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/requests.test.ts), [`test/journal/sigkill.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/sigkill.test.ts), [`test/journal/startup.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/startup.test.ts), [`test/journal/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/store.test.ts), [`test/maintenance.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/maintenance.test.ts), [`test/operator/territories.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/territories.test.ts) |
| TM-DUR-04 | Respaldo y restauración: la instantánea conocida verifica su checksum y deja las filas exactas esperadas | [`test/adversarial/durabilidad.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/durabilidad.test.ts), [`test/db/backup.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/db/backup.test.ts) |
| TM-DUR-05 | Nunca se construye un segundo envelope mientras el primero pueda aplicarse; "no aplicado" solo se declara con prueba | [`test/adversarial/envio.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/envio.test.ts), [`test/cli/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/cli/redeem.test.ts), [`test/db/migrate.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/db/migrate.test.ts), [`test/journal/requests.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/requests.test.ts), [`test/journal/resolve.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/resolve.test.ts), [`test/journal/startup.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/startup.test.ts), [`test/journal/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/journal/store.test.ts), [`test/reads.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/reads.test.ts), [`test/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/routes.test.ts), [`test/submit.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/submit.test.ts) |
| TM-LIM-01 | El cliente no elige su clave de IP: en modo socket las cabeceras se ignoran; en modo cabecera solo valen desde un proxy confiable | [`test/adversarial/privacidad-eventos.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/privacidad-eventos.test.ts), [`test/clientIp.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/clientIp.test.ts), [`test/clientKey.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/clientKey.test.ts) |
| TM-LOG-01 | Los logs no contienen IP en claro, nombres, coordenadas ni códigos | [`test/adversarial/privacidad-eventos.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/privacidad-eventos.test.ts), [`test/invites/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeem.test.ts), [`test/pockets/gateway.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts), [`test/pockets/receiptsRoute.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/receiptsRoute.test.ts), [`test/privacy.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/privacy.test.ts) |
| TM-DB-01 | La base no guarda IP en claro; sales y ventanas vencidas se purgan | [`test/maintenance.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/maintenance.test.ts) |
| TM-EVT-01 | Cada evento del índice se guarda una sola vez, también tras un reinicio, un `SIGKILL` o una página repetida | [`test/adversarial/privacidad-eventos.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/privacidad-eventos.test.ts), [`test/db/migrate.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/db/migrate.test.ts), [`test/events/durability.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/durability.test.ts), [`test/events/indexer.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/indexer.test.ts), [`test/events/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/routes.test.ts), [`test/events/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/store.test.ts), [`test/maintenance.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/maintenance.test.ts) |
| TM-EVT-02 | Lo que el índice no pudo leer consta como hueco, y la API no presenta como completo un tramo que lo tiene | [`test/adversarial/privacidad-eventos.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/adversarial/privacidad-eventos.test.ts), [`test/db/migrate.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/db/migrate.test.ts), [`test/events/indexer.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/indexer.test.ts), [`test/events/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/routes.test.ts), [`test/events/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/store.test.ts), [`test/maintenance.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/maintenance.test.ts) |
| TM-EVT-03 | Los decodificadores solo aceptan la forma exacta de los eventos de v1; lo que no cuadra no se guarda y queda anotado | [`test/events/decode.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/decode.test.ts), [`test/events/indexer.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/indexer.test.ts), [`test/events/routes.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/routes.test.ts) |
| TM-V2-01 | Con el esquema 2, el relayer nunca recibe ni reenvía coordenadas con más precisión que la milésima de grado | [`test/merchants/register.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/merchants/register.test.ts) |
| TM-V2-02 | El nombre del comercio y sus coordenadas no aparecen en logs ni en auditoría | [`test/merchants/register.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/merchants/register.test.ts) |
| TM-V2-03 | Un consentimiento fuera de la lista se rechaza, y con la lista vacía no se registra ningún comercio | [`test/merchants/register.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/merchants/register.test.ts) |
| TM-V2-04 | `audit reconcile` detecta una credencial que el Governance configurado emitió por fuera del canje: la lista con su territorio, su residente, su transacción y su ledger, y sale con 1 | [`test/cli/reconcile.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/cli/reconcile.test.ts) |
| TM-V2-06 | Con un despliegue de esquema 2, el relayer no arranca si su clave firmante deriva a la cuenta admin | [`test/deployments.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/deployments.test.ts), [`test/startup.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/startup.test.ts) |
| TM-V2-11 | `GET /v1/events` no sirve las credenciales de residente que indexa: ni sin filtro, ni con `?kind=`, ni sus fuentes, ni sus huecos | [`test/events/schema2.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/schema2.test.ts) |
| TM-V2-12 | CORS solo en las tres lecturas públicas (`/v1/events`, `/v1/metrics/contribution` y `/v1/health`) y nunca con credenciales: ninguna otra ruta lo lleva, tampoco las que escriben ni las del operador | [`test/cors.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/cors.test.ts) |
| TM-V2-13 | Los decodificadores de v2 solo aceptan la forma exacta de los vectores de los contratos; lo que no cuadra no se guarda y queda anotado como hueco, y los de v1 no se aplican a los eventos de v2 ni al revés | [`test/events/schema2.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/schema2.test.ts), [`test/events/vectors.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/vectors.test.ts) |
| TM-V2-14 | Aparte del contrato que lo emite, ningún evento que sirve la API lleva una dirección que no esté en sus temas o sus datos: tampoco la de quien pagó | [`test/events/schema2.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/schema2.test.ts) |
| TM-V2-15 | La métrica del aporte cuenta cada pago del Pool configurado una sola vez y solo dice `complete: true` si la fuente cubre todo el rango sin ningún hueco | [`test/events/metric.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/metric.test.ts), [`test/events/store.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/events/store.test.ts) |
| TM-V2-21 | Revocar una credencial exige la firma de una llave `credentials` activa: sin firma, con una firma que no cuadra, con una llave retirada o que no consta, o con la de otro propósito, 401 sin leer la cadena ni firmar nada | [`test/operator/credentials.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/credentials.test.ts) |
| TM-V2-22 | Con un despliegue de esquema 2, el canje emite la credencial con `Governance.issue_credential` desde la cuenta del operador; un territorio que no está en el Pool o una dirección que ya tiene credencial se rechazan sin gastar el código ni el cupo | [`test/invites/redeemV2.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeemV2.test.ts) |
| TM-V2-23 | Donde el relayer no es la autoridad emisora (el territorio tiene admin propio, o el operador de Governance ya no es su cuenta), el canje y la revocación responden 403 `NOT_ISSUING_AUTHORITY` antes de firmar nada, el canje sin gastar el código, y si cambió el operador queda además un error en el log | [`test/invites/redeemV2.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/invites/redeemV2.test.ts), [`test/operator/credentials.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/credentials.test.ts) |
| TM-V2-24 | Cada revocación aplicada queda una sola vez en la auditoría, con su transacción, la cierre la petición, la recuperación tras un corte o quien opera, y sigue en el listado de revocaciones aplicadas cuando el diario ya borró su tarea; una que no se aplica no consta | [`test/credentials/revocations.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/credentials/revocations.test.ts), [`test/operator/credentials.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/credentials.test.ts) |
| TM-V2-25 | Revocar una credencial no toca la invitación que la emitió: sigue canjeada, su código no vuelve a emitir y una credencial nueva exige otro código | [`test/operator/credentials.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/operator/credentials.test.ts) |
| TM-PKT-20 | Si el relayer cae a mitad de un cobro, al volver averigua qué pasó y el sobre se paga una sola vez | [`test/pockets/gateway.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts) |
| TM-PKT-21 | El mismo sobre, repetido o a la vez, también con otra firma válida de su llave, se cobra una sola vez y da siempre el mismo resultado, aunque el diario ya borrara la tarea | [`test/pockets/gateway.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts) |
| TM-PKT-22 | Otro sobre de una llave que ya pagó recibe un conflicto, con el digest del que se pagó leído de la cadena, sin gastar comisión; si el nodo del RPC todavía no ha visto el pago, se pide reintentar y no se manda nada | [`test/pockets/gateway.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts) |
| TM-PKT-23 | Un sobre malformado, de otro contrato, por encima del tope, sin una firma válida o vencido se rechaza sin firmar ninguna transacción | [`test/pockets/gateway.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts) |
| TM-PKT-24 | Si otra cuenta cobra la llave mientras la transacción va de camino, hay un solo pago, el fallo queda en el diario y la respuesta es lo que dice la cadena: pagado si era el mismo sobre, conflicto si era otro | [`test/pockets/gateway.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts) |
| TM-PKT-25 | Si la cuenta del relayer no puede pagar la comisión, el cobro falla sin gastar la llave, y otra pasarela cobra el mismo sobre | [`test/pockets/gateway.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts) |
| TM-PKT-26 | Los recibos se firman solo para un bolsillo que está en la cadena, con el paquete que se anotó al abrirlo y con sus claves en su orden: sin el bolsillo, o con un paquete, una clave o un índice cambiados, no se firma ninguno | [`test/pockets/receiptsRoute.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/receiptsRoute.test.ts) |
| TM-PKT-27 | El verificador da nivel A, nivel B o rechazado a cada vector de una raíz de prueba: límite impuesto por el hardware, por Android o ausente, reto de otro bolsillo, raíz ajena, certificado vencido, llave revocada y otra app | [`test/attest/vectors.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/attest/vectors.test.ts) |
| TM-PKT-28 | Las cadenas reales de los teléfonos de prueba dan su nivel con las raíces de Google, y se rechazan sin límite, para otro bolsillo, para otra app, vencidas y revocadas | [`test/attest/phones.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/attest/phones.test.ts) |
| TM-PKT-29 | Si tres transacciones de una llave fallan en la cadena sin que pague, no se manda otra en 24 h, y los sobres de las demás llaves se siguen cobrando | [`test/pockets/gateway.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/pockets/gateway.test.ts) |
| TM-PKT-30 | Con `raiz-relayer redeem` se cobra un sobre sin ningún relayer, desde cualquier cuenta con XLM y con las mismas comprobaciones, y la clave de esa cuenta no pasa por la orden | [`test/cli/redeem.test.ts`](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/test/cli/redeem.test.ts) |

<!-- Hasta aquí escribe scripts/pin_relayer_docs.py. -->

El plan tiene una más, la TM-V2-05: con la clave del operador no se puede cambiar el código de un contrato. La comprueban los contratos, en CT-UPG-01 a 05.

## Lo que se afirma sin un test

Esto lo dice el código o la documentación, y ningún test automático lo comprueba. En un teléfono no corre ninguno. Lo más parecido es `verify-apk`, que instala la app en un emulador y mira que abre.

| Qué se afirma | Qué se sabe |
|---|---|
| El dinero sin invertir de un territorio no paga la propuesta de otro | El Pool compara el monto con el saldo de ese territorio. Los tests de los pagos del Treasury usan un solo territorio con fondo; con dos solo se prueba lo invertido |
| Los contratos v2 invierten en Blend y recuperan lo invertido | Los tests usan un Blend simulado. Contra el de testnet no se ha comprobado |
| La frase semilla se guarda cifrada, con una clave que no sale del Android Keystore | Lo hace una biblioteca de Android, `security-crypto` |
| Las wallets no entran en las copias de seguridad ni pasan a otro teléfono | Lo piden el manifiesto y dos archivos de reglas. Un test lee las reglas, pero ningún teléfono de ninguna marca se ha probado |
| Cerrar la sesión borra la wallet del teléfono | Borra el archivo en el que está. Los demás se quedan: [cuáles](data-inventory.md#el-teléfono) |
| El bloqueo de la app y cada firma con passkey piden huella, rostro o PIN | Se ha leído en el código |
| Quien reinstale la app o cambie de teléfono vuelve a entrar en su wallet passkey, si su gestor de contraseñas conserva la passkey | Los tests simulan la passkey y la red. En testnet se probó desde un ordenador, también con una passkey simulada: [PR #58](https://github.com/JuanWimmin/Protocolo_Raiz/pull/58). En un teléfono solo se ha probado a cerrar la sesión y volver a entrar, [con la 0.5.0-beta.1](../evidence/e3/device/README.md#lo-que-no-se-probó-y-límites): falta hacerlo tras reinstalar la app |
| La app se niega a firmar si el RPC pide además la firma de otra cuenta | Se ha leído en el código. Solo vale para las wallets de frase semilla |
| Todas las conexiones van cifradas | Todas las direcciones son `https`. El test solo mira las del anchor, y la app no fija los certificados de ningún servicio. Desde la 0.6.0 solo cree a las autoridades que trae Android ([test](../android/app/src/test/java/com/raiz/app/privacy/NetworkTrustTest.kt)); hasta la 0.5.1, también a las instaladas en el teléfono |
| El depósito con el anchor funciona de principio a fin | Se probó a mano, en un teléfono, con la versión 0.4.0 de la app: [qué se midió](sep10-sep24-limits.md#lo-que-se-midió) |

Los límites de los contratos que no tienen test llevan una raya en la última columna de [contracts/limits.md](contracts/limits.md#del-código).

## Lo que nada de esto impide

Los quince límites de RAÍZ están en [limits.md](limits.md). En la práctica, quieren decir que nada de lo anterior impide:

- **que el código tenga un fallo.** Nadie de fuera lo ha auditado;
- **que el admin, o quien le robe la clave, cambie las reglas** ([límite 2](limits.md));
- **que el operador decida una votación** donde no hay un admin propio ([límite 3](limits.md));
- **que cualquiera sepa quién pagó, a quién, cuánto y cuándo** ([límite 4](limits.md));
- **que alguien registre un comercio sin permiso de su dueño** ([límite 5](limits.md));
- **que una credencial acabe en manos de quien no reside allí** ([límite 7](limits.md));
- **que se pague una propuesta que se aprobó con engaño.** No hay forma de anularla, y entre el recuento y el pago no hay espera;
- **que quien usa una wallet passkey pierda lo que tiene en ella** si miente [el RPC](#el-rpc-y-horizon) o [el servicio que envía sus transacciones](#los-demás-servicios);
- **que una persona pierda su wallet.** RAÍZ no guarda copia de la frase semilla ni de la passkey, y no puede recuperarlas.

Lo que no impide el relayer tiene su propia lista, más larga: [qué no impide](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/threat-model.md#qué-no-impide).

## Cómo se mantiene al día

[`scripts/check_docs.py`](../scripts/check_docs.py) corre en cada pull request y falla si un test citado aquí no existe con ese nombre en el archivo que se enlaza, o si está desactivado. Comprueba también que la tabla del relayer sea la copia fijada, [`relayer-threat-model.claims.json`](relayer-threat-model.claims.json).

Lo que no puede comprobar es que un test pruebe de verdad lo que dice su fila. Eso lo tiene que mirar una persona.

Cuando sale una versión del relayer, esta orden escribe otra vez la tabla, esa copia y [relayer-api.md](relayer-api.md), desde un clon de su repositorio:

```bash
python3 -I scripts/pin_relayer_docs.py --relayer ../raiz-relayer --ref v0.6.0
```
