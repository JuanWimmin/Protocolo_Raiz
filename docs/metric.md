# Métrica del aporte

Qué proporción de los pagos de la versión 2 se hizo con el aporte encendido. Es la métrica de testnet que pide el SOW para el E3 (plan, sección 9.5). El panel de la landing la lee del relayer; el script `tools/metric` la recalcula desde la cadena sin pasar por el relayer, archiva los eventos crudos y compara los dos valores.

## Definición

Sobre el contrato Pool de `deployments.json`, en el rango de ledgers `[desde, hasta]` declarado, se toman los eventos `payment_v2` de transacciones exitosas, se deduplican por hash de transacción e índice de evento, y la métrica es `encendidos / total`, donde encendido es `contribute = true`, también cuando `contribution = 0`. Se publican los dos conteos, no solo el cociente, y con total 0 la métrica es "sin datos".

## Regla por regla

1. **Contrato.** El Pool de `deployments.json` de esquema 2 (`raiz-deployments/2`, campo `contracts.pool.id`). El archivo de v1 no sirve: su Pool no emite `payment_v2`. La métrica cuenta los pagos de todos los territorios del Pool, sin filtrar por territorio.
2. **Rango.** `[desde, hasta]` con los dos extremos incluidos. Se declara antes de medir: es un tramo de la semana del release que quepa en la ventana del RPC con margen (ver Completitud). Un evento está o no en el rango según su ledger, que antes se coteja con el que lleva su `id`: si no coinciden, el cálculo falla.
3. **Evento.** De tipo `contract`, emitido por ese Pool y con el símbolo `payment_v2` como primer tema: el tema se decodifica y se compara el símbolo, no el texto base64. Tiene la forma de la sección 4.2: temas `[payment_v2, territorio, comercio]` y datos `{ asset, price, contribution, contribute }`. No lleva la dirección del pagador. Un `payment_v2` del Pool que no tenga esa forma, o un evento del Pool cuyo primer tema no se pueda leer, no se descarta en silencio: el cálculo falla.
4. **Transacciones exitosas.** Desde el protocolo 23, un evento de contrato solo queda en el ledger si su transacción tuvo éxito, y `getEvents` ya no devuelve eventos de diagnóstico. El RPC 30 tampoco devuelve el campo `inSuccessfulContractCall`, que se quitó en la 30.0.0. Por eso no hay un campo que marque un evento de una transacción fallida: la garantía la da el protocolo. Si un RPC anterior trae ese campo en `false`, el evento no cuenta.
5. **Deduplicación.** La clave es el hash de la transacción más el índice del evento, que son los 10 últimos dígitos del `id` que da el RPC. Las copias idénticas cuentan una vez: pasa, por ejemplo, cuando dos páginas se solapan. Si llegan dos eventos distintos con la misma clave o con el mismo `id`, el cálculo falla.
6. **Encendido.** `contribute = true`. Cuenta también cuando `contribution = 0`: con un precio de 1 a 49 unidades mínimas, el 2 % redondea a 0. La métrica mide la decisión del pagador, no el dinero que llegó al fondo. Apagado es `contribute = false`.
7. **Resultado.** `total` (pagos v2 que entran), `encendidos` y el cociente `encendidos / total`. Con `total = 0`, el cociente es "sin datos".

## Completitud

Un valor parcial no se publica como completo:

- Si el RPC ya no conserva el ledger `desde`, `collect` falla y dice desde qué ledger conserva. El RPC retiene unos 7 días: el 2026-12-09, `getHealth` daba `ledgerRetentionWindow = 120960` ledgers en testnet (RPC 30.0.1).
- Si el RPC todavía no llegó al ledger `hasta`, el rango no ha terminado y `collect` falla.
- Por eso el rango tiene que caber en la ventana con margen. El 2026-12-09, entre el ledger más antiguo y el último que conservaba el RPC había 604798 s, 7 días. Un rango de 7 días enteros solo se podría leer en los segundos siguientes a su cierre: el rango declarado tiene que ser más corto, con el margen que necesite el job para correr después de que cierre.
- Si el RPC es de otra red que la de `deployments.json`, `collect` falla antes de leer eventos.
- Si `getEvents` devuelve el mismo cursor antes de llegar a `hasta` (un nodo atrasado detrás del balanceador), `collect` espera y repite la petición; la página repetida no se archiva. Si el cursor sigue sin avanzar, falla.
- Antes de escribir, `collect` pasa a las páginas la misma comprobación de cadena que hace `verify` (ver más abajo): no escribe una carpeta que `verify` rechazaría.
- Todo o nada: `collect` escribe en una carpeta temporal junto a la de destino y la renombra al final. Si algo falla antes, no queda ningún archivo. Tampoco sobrescribe una métrica ya archivada: la carpeta de destino, si existe, tiene que estar vacía o tener solo un `.gitkeep`, que se cambia por la métrica.

## Cómo se recalcula

Con Node 24 y, la primera vez, `npm ci`:

```sh
cd tools/metric
node src/cli.ts collect --rpc-url https://soroban-testnet.stellar.org \
  --deployments ../../deployments.json --from-ledger A --to-ledger B \
  --out ../../evidence/e3/metric/
node src/cli.ts verify --dir ../../evidence/e3/metric/ --deployments ../../deployments.json
node src/cli.ts compare --relayer-url https://<relayer> --dir ../../evidence/e3/metric/ \
  --deployments ../../deployments.json
```

- `collect` lee el rango con `getEvents`, filtrando por el ID del Pool y por el tema `payment_v2`. Pagina hasta agotarlo: la primera página se pide por ledger y las siguientes por cursor. Cada llamada recorre como mucho 10.000 ledgers, y una página vacía no significa que se acabó. Después aplica la definición y archiva.
- `verify` no usa la red. Recalcula la métrica desde las páginas archivadas y falla si no coincide con `metric.json`. Si la carpeta no existe, está vacía o solo tiene `.gitkeep`, todavía no hay métrica archivada: lo dice y sale con 0.
- `compare` comprueba primero el archivo como `verify`. Después pide al relayer `GET /v1/metrics/contribution?fromLedger=A&toLedger=B`, que responde, entre otros, `{ fromLedger, toLedger, total, contributeOn, complete }`, y falla en tres casos: si los conteos difieren, si el relayer responde por otro rango o si dice que su índice no está completo (`complete: false`).
- Con `--deployments`, `verify` y `compare` exigen además que la métrica archivada sea del Pool (`contracts.pool.id`) y de la red (`networkPassphrase`) de ese `deployments.json`. Sin esa opción solo comprueban que el archivo se sostiene por sí mismo, aunque sea de otro Pool o de otra red. Si todavía no hay métrica archivada, `deployments.json` no se lee.
- El workflow `metric` llama siempre a `verify` y a `compare` con `--deployments`.

Códigos de salida: 0 si todo está bien; 1 si la métrica no se pudo calcular, no se sostiene o no coincide; 2 si los argumentos están mal puestos.

### En CI

El workflow `metric` tiene dos jobs:

- **`metric`**, en cada pull request y en cada push a `main`, sin red: los tests de la herramienta y `verify` de lo archivado.
- **`testnet`**, solo a mano (Actions → metric → Run workflow), con el rango declarado en `from_ledger` y `to_ledger`. Corre `collect`, `verify` y `compare`, y falla si el relayer no da los mismos conteos o si su índice no cubre el rango. Deja la métrica y sus páginas crudas como artefacto `metric`; ese contenido es el que se archiva en `evidence/e3/metric/` con un pull request.

## El panel

La landing (`landing/index.html`, "El aporte, medido") lee `GET /v1/metrics/contribution` del relayer al abrirse. Enseña la proporción, los dos conteos, el rango y si el índice está completo.

- El rango sale de `METRICA`, al final del script de la página: `desde` es el primer ledger y `hasta`, el último. Con `desde: 0`, el panel no sale ni pide nada; con `hasta: 0`, llega hasta donde haya leído el índice.
- Cuando hay una métrica archivada, el panel tiene que declarar el rango de `metric.json`. Lo exige un test, para que el número de la página sea el que el script recalcula.
- Si el índice no cubre el rango, el panel no enseña los conteos: dice que no hay métrica y por qué.
- El porcentaje se corta a un decimal hacia abajo: 999 de 1000 es 99,9 %, no 100 %.

### Qué queda archivado

```text
evidence/e3/metric/
  metric.json       el resultado
  pages/0001.json   cada página de getEvents: { request, response }, con la
  pages/0002.json   respuesta tal como la devolvió el RPC
  …
```

`metric.json` lleva:

- la red, el contrato, el evento y el rango;
- `total`, `contributing` y `ratio` (un número, o `"sin datos"`);
- en `rpc`, qué ledger más antiguo conservaba el RPC al servir la primera página y el último que tenía. Del RPC solo se anota el origen (esquema, host y puerto): si la URL lleva la clave de un proveedor, la clave no acaba en el repo;
- en `events`, el desglose de lo que sirvió el RPC: cuántos eventos llegaron, cuántos eran copias y por qué no entró cada uno de los demás;
- la lista de páginas con la huella de cada una;
- la fecha y la versión de la herramienta.

La huella es el SHA-256 del contenido JSON de la página en una línea, no de los bytes del archivo. Así no cambia cuando git convierte los finales de línea al sacar el repo en Windows.

`verify` hace cuatro comprobaciones, más una con `--deployments`: que la métrica es del Pool y de la red de ese archivo. Que están las páginas listadas, ni una más ni una menos, cada una con su huella. Que forman una cadena que cubre el rango: la primera se pidió desde `desde`, cada una con el cursor de la anterior y todas con el mismo filtro; el RPC conservaba `desde`, los cursores avanzan y la última página es la primera cuyo cursor recorrió `hasta`. Que la definición, aplicada otra vez, da los mismos conteos y el mismo desglose. Y, por la huella, que ningún evento cambió, sobra o falta. La comprobación de la cadena es la misma que `collect` hace antes de escribir.

## Límites

- **Es de testnet, con pagos de prueba.** Los pagos los hacen el equipo y quienes prueban la app, con USDC de prueba. La métrica no mide el comportamiento de visitantes reales, ni sirve para estimar cuánto aportarían.
- **Cuenta pagos, no personas.** Ningún evento de los contratos de RAÍZ lleva al pagador (D-21). Un mismo pagador puede pesar mucho si paga muchas veces.
- **La retención del RPC es de unos 7 días.** Pasado ese plazo, el RPC público ya no puede recalcular el valor. Por eso se archivan los eventos crudos: después, el valor se recomprueba desde el archivo con `verify`. Contra la cadena solo se podría recomprobar con un nodo de archivo o con la historia completa.
- **Lo archivado es lo que dijo el RPC.** `verify` comprueba que el valor se sigue de las páginas archivadas y que estas cubren el rango. No comprueba que el RPC dijera la verdad: para eso hay que repetir `collect` dentro de la ventana, contra otro RPC si se quiere un segundo testigo.
- **Las transacciones exitosas las garantiza el protocolo, no el script.** El script no consulta cada transacción con `getTransaction`. Se apoya en que, desde el protocolo 23, solo quedan los eventos de las transacciones que tuvieron éxito.
- **La comparación con el relayer cubre un rango concreto.** El relayer calcula la métrica desde su propio índice (R6). Si ese índice no está completo para el rango, `compare` falla aunque los números coincidan.
