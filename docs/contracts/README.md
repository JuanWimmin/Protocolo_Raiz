# Contratos de RAÍZ v2

**Solo testnet, sin auditoría de seguridad, no apto para dinero real.**

Los cinco contratos Soroban de v2, `pocket`, el del pago diferido, y una biblioteca común, en el workspace de `contracts/`: Rust 1.97.1 y soroban-sdk 30.0.0. El pago diferido está en desarrollo: el relayer usa `pocket` desde su versión 0.6.0, y la app, para separar el dinero, pagar y cobrar; falta probarlo entero con dos teléfonos. Esta carpeta describe el código de `main`. Si algo de aquí no coincide con el código, manda el código. Cómo encajan los contratos con la app y con el relayer está en [architecture.md](../architecture.md).

## Qué hace cada contrato

| Contrato | Crate | Qué hace en v2 |
|---|---|---|
| Pool | `pool` | Registra territorios y comercios. Cobra los pagos: el precio entero va al comercio y, si el pagador lo elige, un aporte del 2 % va al fondo del territorio, que guarda el Pool. Invierte la parte ociosa del fondo a través del adaptador y paga del fondo cuando el Treasury se lo pide |
| Governance | `governance` | Emite y revoca credenciales de residente por territorio, crea propuestas de gasto del fondo, recoge los votos y hace el recuento: quórum del 30 % del censo al crear la propuesta y mayoría simple |
| Treasury | `treasury` | Ejecuta una propuesta aprobada: lo puede pedir cualquiera, y el Treasury paga del fondo del territorio al destinatario y deja la ejecución registrada |
| Rewards | `rewards` | Da puntos al pagador por cada aporte, guarda los premios de cada territorio y registra los canjes |
| Adaptador de rendimiento | `yield_adapter` | Deposita en Blend lo que el Pool invierte y lleva las shares de cada territorio |
| Pago diferido | `pocket` | Bloquea fondos de quien paga y, después, los entrega a los comercios que traigan un sobre firmado sin señal. Cobra por el Pool y devuelve lo que sobra. Lo explica [su especificación](../protocol/pocket-envelope-v1.md) |
| Biblioteca común | `raiz-common` | No se despliega. Roles, comprobación de direcciones de contrato, `upgrade` y TTL, compartidos por todos |

Todos tienen `upgrade`, `version()` y `config()`. `version()` devuelve 2 en los cinco de v2 (D-49) y 1 en `pocket`.

## Cómo se relacionan

```text
Pago:       pagador ─▶ Pool ─▶ Rewards           (accrue_points)
Inversión:  Pool ─▶ adaptador ─▶ Blend            (deposit, withdraw)
Ejecución:  Governance ─▶ Treasury ─▶ Pool         (propuesta aprobada, pago del fondo)
Diferido:   cualquiera ─▶ pocket ─▶ Pool ─▶ Rewards (un sobre, con pocket como pagador)
```

Quién llama a quién, en el código:

| Llama | A | Funciones | Para qué |
|---|---|---|---|
| Pool | Rewards | `accrue_points` | Puntos al pagador en cada pago con aporte |
| Pool | Adaptador | `deposit`, `withdraw`, `shares_of`, `value_of` | Invertir y rescatar el fondo, y leer lo invertido |
| Adaptador | Blend | `submit`, `get_reserve`, `get_positions`, `get_config`, `claim` | Depositar, retirar, valorar y reclamar emisiones |
| Treasury | Governance | `tally`, `get_proposal`, `mark_executed` | Comprobar que la propuesta pasó y marcarla ejecutada |
| Treasury | Pool | `get_vault_shares`, `redeem_from_vault`, `withdraw_to` | Rescatar lo invertido del territorio y pagar del fondo |
| Pool | Contrato del activo | `transfer` | Mover el dinero |
| `pocket` | Pool | `config`, `pay_merchant` | Saber cuál es el activo, al desplegarse, y pagar cada sobre |
| `pocket` | Contrato del activo | `transfer`, `balance` | Bloquear los fondos, comprobar que en cada cobro sale justo lo del sobre y reembolsar lo que sobra |

Al depositar, el dinero pasa del adaptador a Blend con un `transfer` que llama Blend, no el adaptador: el adaptador solo lo autoriza.

Cada contrato guarda en su constructor las direcciones de los otros con los que trata, y ninguna función las cambia (D-25; tests `ct_ctor_04_*`). Como se referencian en círculo, sus IDs se calculan antes de desplegar (7.2.3).

## Dónde están los IDs

En [`deployments.json`](../../deployments.json), en la raíz del repo. El archivo de v2 lleva el campo `schema` con el valor `raiz-deployments/2`; si no lo lleva, todavía es el de v1.

Lo escribe el workflow [`deploy-testnet`](../../.github/workflows/deploy-testnet.yml), que abre un PR con él, con `manifest.json` y con `evidence/e2/`. Al llegar el de v2, el de v1 se conserva como `deployments.v1.json`. Cómo se comprueba un despliegue está en [deployment.md](../deployment.md#comprobar-los-contratos).

El de `pocket` va aparte, en [`deployments.pocket.json`](../../deployments.pocket.json). Lo deja en una rama el workflow [`deploy-pocket`](../../.github/workflows/deploy-pocket.yml), con la copia que lee la app, `evidence/s3/d1/` y [su informe](../../evidence/s3/d1/REPORT.md).

## Compilar y probar

```bash
cd contracts
bash scripts/test.sh                                   # los dos juegos de Wasm y cargo test --workspace --locked
stellar contract build --locked --out-dir target/wasm  # los Wasm optimizados, con el toolchain del repo
```

- El Wasm optimizado es el de `--out-dir`. Con `--out-dir`, el de `target/wasm32v1-none/release/` queda sin optimizar y tiene otro SHA-256 (detalle en [roles.md](roles.md#b-actualizar-un-contrato)).
- Lo que despliega en testnet el workflow `deploy-testnet` no sale de esa orden, y tiene otro SHA-256: compila con `contracts/scripts/build-wasm.sh`, en la imagen de stellar-cli 30.0.1 fijada por digest y con el toolchain de la imagen. `verify-build` (`.github/workflows/evidence.yml`) recompila el commit del manifiesto y compara los SHA-256.
- El job `wasm` de CI (`.github/workflows/contracts.yml`) publica el tamaño y el SHA-256 de cada uno, y falla si alguno pasa de su presupuesto (`contracts/wasm-budget.txt`).
- Los vectores compartidos están en `contracts/vectors/`: `payment_v2.json`, `events.json` y `errors.json`, para el relayer y la app, y `storage_keys.json`, para `tools/ttl`. Los del pago diferido, en `contracts/vectors/pocket/`: `envelope-v1.json`, para firmar y leer sobres y recibos, y `contract-v1.json`, lo que hace el contrato al abrir, cobrar y reembolsar, qué guarda y qué aporte cobra por varios montos, para comprobar la evidencia de su despliegue y el cliente de la app.
- El inventario de claves para `tools/ttl` está en `contracts/key-classes.json`. El de `pocket`, en `contracts/vectors/pocket/key-classes.json`.

## Documentos

- [reference.md](reference.md): por contrato, cada función con su firma, quién la llama, qué hace y qué errores da; cada evento; cada error con su número. Al final, las diferencias con el plan.
- [keys.md](keys.md): cada clase de clave de almacenamiento, con su durabilidad, su ciclo de vida, cómo se enumera y qué llamadas la extienden. También las reglas de TTL y `upgrade`.
- [roles.md](roles.md): admin, operador, admin de un territorio y cualquiera, función por función. Lo que puede un relayer comprometido, y dos procedimientos para quien tiene la clave del admin: rotar el operador y actualizar un contrato.
- [limits.md](limits.md): los límites generales que tocan a los contratos, tal cual, y los que salen del código, con su valor y su test.
