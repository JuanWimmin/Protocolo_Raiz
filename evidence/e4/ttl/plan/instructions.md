# Plan de TTL

Red: testnet ("Test SDF Network ; September 2015")
Ledger del plan: 6294732
Objetivo: 120 días (2073600 ledgers)
Cuenta que paga: GCWXYQPQWI7CPGUEEY6EMZ5YWCE5NLHRBQ6MFHZFY2TFINPGNIOU3Q4B
planHash: a1b94d075bc8c1ef012f38928413c0521d0a29b121a6bb25b1c6a1e30a2c2bd7

## Qué hace

Entradas que deben vivir, con un TTL por debajo del objetivo, que se extienden hasta él: 24, en 1 transacción ExtendFootprintTTL sin firmar.

Ya llegan al objetivo: 14. No existen (su clase es optional): 11. Pueden archivarse porque su when no se cumple: 0.

Comisión de inclusión: 100 stroops por transacción. Comisión máxima de todo el plan: 57492768 stroops.

## Cómo se firma y se envía

Cada transacción vale antes del ledger 6295453: 720 ledgers desde el plan, unos 60 minutos. Pasado ese ledger la red la rechaza y hay que generar otro plan.

Se firman tal cual, con la cuenta que paga, sin volver a simularlas ni cambiar la comisión, y se envían en este orden: las secuencias van seguidas.

| Archivo | Secuencia | Entradas | Comisión máxima (stroops) | Hash |
| --- | --- | --- | --- | --- |
| tx-001.xdr | 27035659487150081 | 24 | 57492768 | c84c3533a1810a7dc1cc6c04994a653c6c94e4e08e00eca78e32924f720664c3 |

Con la CLI de Stellar (comprobado con la 30.0.1), por cada archivo:

```
stellar tx sign --sign-with-key IDENTIDAD --network testnet tx-001.xdr > tx-001.firmada.xdr
stellar tx send --network testnet tx-001.firmada.xdr
```

Las copias firmadas, fuera de esta carpeta: `ttl submit` no admite en ella un `.xdr` que no sea del plan.

O con `ttl submit`, desde `tools/ttl` y con la clave en una variable de entorno (nunca en un argumento ni en un archivo):

```
node src/cli.ts submit --plan CARPETA_DEL_PLAN --secret-env NOMBRE_DE_LA_VARIABLE --out resultado.json
```

`ttl submit` comprueba antes que el plan sigue siendo el de este planHash, que la red, la secuencia y la validez cuadran, y no firma nada que no esté aquí. Si se corta a mitad, se vuelve a correr igual: reconoce por su hash lo que ya entró.
