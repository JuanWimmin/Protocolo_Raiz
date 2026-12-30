---
description: Corre los tests del workspace de contratos (scripts/test.sh)
allowed-tools: Bash, Read
---

Ejecuta todos los tests del workspace de contratos Soroban:

```bash
cd contracts && bash scripts/test.sh 2>&1 | tail -80
```

`scripts/test.sh` compila antes los Wasm dos veces, porque los tests de actualización
(CT-UPG) los usan, y después corre `cargo test --workspace --locked`. Hace falta stellar-cli 30
o posterior.

Si hay errores de compilación o tests fallidos:
1. Identifica el archivo y línea exactos del error.
2. Si el error es claro y de bajo riesgo (typo, import faltante, tipo incorrecto), arréglalo directamente.
3. Si el error sugiere que el código y la referencia (`docs/contracts/reference.md`) ya no dicen lo mismo, avisa antes de tocar.
4. No marques la tarea como completa hasta que `bash scripts/test.sh` pase verde.

Reporta al final:
- Número de tests pasados / fallados por crate.
- Cualquier warning relevante.
