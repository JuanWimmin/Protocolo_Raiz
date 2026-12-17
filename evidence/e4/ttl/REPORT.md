# TTL de RAÍZ en testnet: plan, envío y huellas

Lo escribe `node src/cli.ts report` (tools/ttl) con los archivos de esta carpeta, y lo comprueba sin red
`node src/cli.ts verify --dir <esta carpeta> --deployments <deployments.json>`: el plan cuadra
consigo mismo, el resultado de `submit` es de ese plan, el informe de huellas tiene sus mismas
entradas y este archivo sale de los tres.

- Red: `testnet` (`Test SDF Network ; September 2015`).
- Plan `a1b94d075bc8c1ef012f38928413c0521d0a29b121a6bb25b1c6a1e30a2c2bd7`, leído en el ledger 6294732: 1 transacción para 24 entradas, hasta 120 días (2073600 ledgers), válida antes del ledger 6295453. Paga `GCWXYQPQWI7CPGUEEY6EMZ5YWCE5NLHRBQ6MFHZFY2TFINPGNIOU3Q4B`.
- Envío: `complete`. Relectura en el ledger 6294734: 24 de 24 entradas llegan al objetivo.
- Huellas, en el ledger 6294732: `incomplete`; 68 funciones: 49 comprobadas, 6 que no se simulan, 13 sin comprobar y 0 sin caso; 0 hallazgos.
- Entradas (SHA-256 de su contenido): manifiesto `98cf885f964fd756708c83bbca21ffaf539d5ad449180a4499cc670bbdfe1a62`, `deployments.json` `776e3a2eea2bcdaee9d78a9dd04f47db51617a09aca69836afcc52b95dff5538`, lista `credentials` `6ea72e4717b85b69f0c3d50818ab8dfbc888089cb915ff47c58003de04d0d002`.

## Transacciones

| # | Hash | Estado | Ledger | Comisión máxima | Comisión cobrada | Resultado | Entradas |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | c84c3533a1810a7dc1cc6c04994a653c6c94e4e08e00eca78e32924f720664c3 | applied | 6294734 | 57492768 | 49964196 | txSuccess | 24 |

Comisiones en stroops. Cobrado en total: 49964196 stroops (4,9964196 XLM), de un máximo de 57492768.

## TTL antes y después

Por clase, el TTL más bajo de sus entradas extendidas: antes, en el ledger del plan; después, en el de la relectura.

| Clase | Entradas | TTL antes | TTL después | Llegan al objetivo |
| --- | --- | --- | --- | --- |
| pool Territory | 1 | 1794845 (103,9 días) | 2073600 (120 días) | 1 de 1 |
| pool Merchant | 12 | 239657 (13,9 días) | 2073600 (120 días) | 12 de 12 |
| pool TerritoryMerchants | 1 | 1316325 (76,2 días) | 2073600 (120 días) | 1 de 1 |
| governance Proposal | 2 | 359545 (20,8 días) | 2073600 (120 días) | 2 de 2 |
| governance Census | 2 | 359527 (20,8 días) | 2073600 (120 días) | 2 de 2 |
| governance TerritoryProposals | 2 | 239915 (13,9 días) | 2073600 (120 días) | 2 de 2 |
| treasury TotalExecutions | 1 | 2071937 (119,9 días) | 2073600 (120 días) | 1 de 1 |
| rewards RewardCount | 1 | 2071937 (119,9 días) | 2073600 (120 días) | 1 de 1 |
| rewards RedemptionCount | 1 | 2071937 (119,9 días) | 2073600 (120 días) | 1 de 1 |
| asset Balance | 1 | 2071937 (119,9 días) | 2073600 (120 días) | 1 de 1 |

## Huellas

- `pool.redeem_from_vault`: sin comprobar: falta estado: ningún territorio tiene porciones en el adaptador; con valores de relleno, la simulación falló: HostError: Error(Contract, #502)
- `governance.create_proposal`: sin comprobar: falta estado: la lista de credenciales está vacía: no hay ningún residente con el que llamarla; con valores de relleno, la simulación falló: HostError: Error(Contract, #203)
- `governance.get_credential`: sin comprobar: falta estado: la lista de credenciales está vacía: no hay ningún residente con el que llamarla; con valores de relleno, la simulación falló: HostError: Error(Contract, #203)
- `governance.mark_executed`: sin comprobar: la simulación falló: HostError: Error(Contract, #210)
- `governance.revoke_credential`: sin comprobar: falta estado: la lista de credenciales está vacía: no hay ningún residente con el que llamarla; con valores de relleno, la simulación falló: HostError: Error(Contract, #203)
- `governance.vote`: sin comprobar: falta estado: la lista de credenciales está vacía: no hay ningún residente con el que llamarla; con valores de relleno, la simulación falló: HostError: Error(Contract, #203)
- `treasury.execute_proposal`: sin comprobar: la simulación falló: HostError: Error(Contract, #301)
- `treasury.get_execution`: sin comprobar: falta estado: no hay ninguna ejecución; con valores de relleno, la simulación no falla, pero no cuenta
- `rewards.claim_redemption`: sin comprobar: falta estado: no hay ningún canje; no se sabe el artesano del premio del canje 0; con valores de relleno, la simulación falló: HostError: Error(Contract, #405)
- `rewards.get_redemption`: sin comprobar: falta estado: no hay ningún canje; con valores de relleno, la simulación falló: HostError: Error(Contract, #405)
- `rewards.get_reward`: sin comprobar: falta estado: no hay ningún premio; con valores de relleno, la simulación falló: HostError: Error(Contract, #402)
- `rewards.redeem`: sin comprobar: falta estado: no hay ningún premio; no se sabe de ningún pagador con puntos (los puntos no se enumeran y no hay canjes); con valores de relleno, la simulación falló: HostError: Error(Contract, #402)
- `yield_adapter.withdraw`: sin comprobar: falta estado: ningún territorio tiene porciones en el adaptador; con valores de relleno, la simulación falló: HostError: Error(Contract, #502)

Hallazgos: ninguno. Toda clave de RAÍZ de las huellas está en lo que la CLI enumera o tiene su razón.
