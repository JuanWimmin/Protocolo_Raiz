# tools/acceptance

El índice de evidencia de los SOW 2 y 3. `evidence/index.json` tiene una entrada por cada
verificación de la tabla de aceptación (sección 6.1 de cada SOW): qué se afirma, dónde está la prueba y
con qué orden se recomprueba. Los entregables del SOW 2 son E1 a E4, y los del 3, D1 en adelante. De ahí salen [`EVIDENCE.md`](../../EVIDENCE.md) y
[`EVIDENCE.en.md`](../../EVIDENCE.en.md), que no se editan a mano.

Node 24 (`.nvmrc`), sin dependencias de ejecución.

```bash
cd tools/acceptance
npm ci --ignore-scripts
npm run typecheck
npm test
node src/cli.ts render    # escribe las dos páginas
node src/cli.ts check     # sin red: el índice vale y las páginas están al día
node src/cli.ts verify --relayer ../../../raiz-relayer    # vuelve a comprobar cada fila
```

`verify` abre los enlaces de cada fila y corre sus órdenes, que son las mismas que enseña la página.
Algunas son de otras herramientas: antes hay que correr `npm ci --ignore-scripts` en `tools/evidence`,
`tools/metric`, `tools/ttl` y `tools/pocket-vectors`, y en `raiz-relayer`.
El workflow `acceptance` corre `check` en cada pull request y `verify` a mano.

## Cómo se completa una fila

1. Quita `pending` y pon en `links` dónde está la prueba: una URL https o una ruta del repositorio. La
   de un Markdown puede llevar detrás la sección que se abre: `#el-pago-sin-señal`.
2. Pon en `checks` la orden que la recomprueba. No hay shell: `run` es la lista de argumentos, y el
   programa es `node`, `python3`, `bash` (con un archivo del repositorio) o `gh`. `in` empieza por
   `Protocolo_Raiz` o `raiz-relayer`. Con `output`, la orden tiene que escribir además ese texto.
3. Si tiene que mirarla alguien, di por qué en `person`. Una fila que solo afirma que unos
   documentos están donde dice no necesita ni lo uno ni lo otro: se comprueba abriéndolos.
4. Cuando exista el tag del entregable, pon su SHA completo en `commit`.
5. Corre `render` y sube el índice con las páginas.

Las filas no se pueden quitar: la lista está en `REQUIRED` (`src/index-file.ts`). Para añadir un
entregable, van ahí sus filas, y en `SOWS`, su SOW.

## Lo que no comprueba

- Que una página diga lo que dice su enlace: solo que responde. Las transacciones se miran en Horizon
  (`tx`), porque Stellar Expert responde igual a un hash que no existe.
- Horizon pierde las transacciones con cada reset de testnet. La evidencia archivada en `evidence/` se
  comprueba sin red.
