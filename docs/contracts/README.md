# Contratos de RAÍZ v2

**Solo testnet, sin auditoría de seguridad, no apto para dinero real.**

Cinco contratos Soroban y una biblioteca común, en el workspace de `contracts/`: Rust 1.97.1 y soroban-sdk 30.0.0. Esta carpeta los documenta tal como están en `main`; los contratos no cambian desde b828ee0. Si algo de aquí no coincide con el código, manda el código. El E4 revisará la carpeta contra el código etiquetado (sección 10.3 del plan).

## Qué hace cada contrato

| Contrato | Crate | Qué hace en v2 |
|---|---|---|
| Pool | `pool` | Registra territorios y comercios. Cobra los pagos: el precio entero va al comercio y, si el pagador lo elige, un aporte del 2 % va al fondo del territorio, que guarda el Pool. Invierte la parte ociosa del fondo a través del adaptador y paga del fondo cuando el Treasury se lo pide |
| Governance | `governance` | Emite y revoca credenciales de residente por territorio, crea propuestas de gasto del fondo, recoge los votos y hace el recuento: quórum del 30 % del censo al crear la propuesta y mayoría simple |
| Treasury | `treasury` | Ejecuta una propuesta aprobada: lo puede pedir cualquiera, y el Treasury paga del fondo del territorio al destinatario y deja la ejecución registrada |
| Rewards | `rewards` | Da puntos al pagador por cada aporte, guarda los premios de cada territorio y registra los canjes |
| Adaptador de rendimiento | `yield_adapter` | Deposita en Blend lo que el Pool invierte y lleva las shares de cada territorio |
| Biblioteca común | `raiz-common` | No se despliega. Roles, comprobación de direcciones de contrato, `upgrade` y TTL, compartidos por los cinco |

Los cinco tienen `upgrade`, `version()` y `config()`. `version()` devuelve 2 en los cinco (D-49).

## Cómo se relacionan

```text
Pago:       pagador ─▶ Pool ─▶ Rewards           (accrue_points)
Inversión:  Pool ─▶ adaptador ─▶ Blend            (deposit, withdraw)
Ejecución:  Governance ─▶ Treasury ─▶ Pool         (propuesta aprobada, pago del fondo)
```

Quién llama a quién, en el código:

| Llama | A | Funciones | Para qué |
|---|---|---|---|
| Pool | Rewards | `accrue_points` | Puntos al pagador en cada pago con aporte |
| Pool | Adaptador | `deposit`, `withdraw`, `shares_of`, `value_of` | Invertir y rescatar el fondo, y leer lo invertido |
| Adaptador | Blend | `submit`, `get_reserve`, `get_positions`, `get_config`, `claim` | Depositar, retirar, valorar y reclamar emisiones |
| Treasury | Governance | `tally`, `get_proposal`, `mark_executed` | Comprobar que la propuesta pasó y marcarla ejecutada |
| Treasury | Pool | `get_vault_shares`, `redeem_from_vault`, `withdraw_to` | Rescatar lo invertido del territorio y pagar del fondo |
| Pool y adaptador | Contrato del activo | `transfer` | Mover el dinero |

Cada contrato guarda en su constructor las direcciones de los otros con los que trata, y ninguna función las cambia (D-25; tests `ct_ctor_04_*`). Como se referencian en círculo, sus IDs se calculan antes de desplegar (7.2.3).

## Dónde están los IDs

En `deployments.json`, en la raíz del repo, con el esquema `raiz-deployments/2` de la sección 4.5 del plan. Ese archivo lo escribe el workflow `deploy-testnet` de C7 (PR #21), que lo sube con `manifest.json` y `evidence/e2/` en un PR. El 9-dic-2026 ese workflow no se había ejecutado nunca (`gh run list --workflow deploy-testnet.yml`, vacío). Hasta entonces, el `deployments.json` de la raíz es el de v1, sin campo `schema`. La sección 4.5 dice que se conservará como `deployments.v1.json`.

## Compilar y probar

Desde `contracts/`:

```bash
bash scripts/test.sh                                   # los dos juegos de Wasm y cargo test --workspace --locked
stellar contract build --locked --out-dir target/wasm  # los cinco Wasm optimizados, con el toolchain del repo
```

- El Wasm optimizado es el de `--out-dir`. Con `--out-dir`, el de `target/wasm32v1-none/release/` queda sin optimizar y tiene otro SHA-256 (detalle en [roles.md](roles.md#b-actualizar-un-contrato)).
- Lo que despliega en testnet el workflow `deploy-testnet` no sale de esa orden: compila con `contracts/scripts/build-wasm.sh`, en la imagen de stellar-cli 30.0.1 fijada por digest y con el toolchain de la imagen, y `verify-build` (`.github/workflows/evidence.yml`) recompila el commit del manifiesto y compara los SHA-256.
- El job `wasm` de CI (`.github/workflows/contracts.yml`) publica el tamaño y el SHA-256 de cada uno, y falla si alguno pasa de su presupuesto (`contracts/wasm-budget.txt`).
- Los vectores que comparten el relayer y la app están en `contracts/vectors/`: `payment_v2.json`, `events.json` y `errors.json`.
- El inventario de claves para la CLI de TTL está en `contracts/key-classes.json`.

## Documentos

- [reference.md](reference.md): por contrato, cada función con su firma, quién la llama, qué hace y qué errores da; cada evento; cada error con su número. Al final, las diferencias con la sección 4 del plan.
- [keys.md](keys.md): cada clase de clave de almacenamiento, con su durabilidad, su ciclo de vida, cómo se enumera y qué llamadas la extienden. También las reglas de TTL, `upgrade` y el coste.
- [roles.md](roles.md): admin, operador, admin de un territorio y cualquiera, función por función. Lo que puede un relayer comprometido, y dos procedimientos para quien tiene la clave del admin: rotar el operador y actualizar un contrato.
- [limits.md](limits.md): los límites de la sección 13 que tocan a los contratos, tal cual, y los que salen del código.
