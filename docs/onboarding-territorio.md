# Poner un territorio en RAÍZ: protocolo de onboarding

> **Solo testnet, sin auditoría de seguridad, no apto para dinero real.**
>
> Los demás [límites](limits.md) que tocan a este protocolo, tal cual:
>
> - La cuenta del operador registra comercios y emite y revoca credenciales. Quien emite las credenciales decide quién vota en las propuestas futuras.
> - El consentimiento del comercio lo afirma el operador; no lo prueba una firma del comercio. El comercio puede darse de baja por sí mismo; lo ya publicado en cadena no se borra.
> - Las coordenadas son una celda de una milésima de grado, unos 111 m de lado en latitud. El nombre, si se da, es público.
> - El código de invitación es al portador y no prueba control de la dirección.
> - La IP se seudonimiza, no se anonimiza.

El protocolo, paso a paso, para poner un territorio en RAÍZ v2: quién decide qué es público, quién es el operador y con qué llaves, cómo se da de alta el territorio y se siembran sus comercios, cómo se emiten los códigos de invitación, qué acepta cada comercio y cómo se da de baja. El ejemplo es el de la demo: el territorio `la-candelaria`, con el fixture [`fixtures/la-candelaria.testnet.json`](../fixtures/la-candelaria.testnet.json) y la herramienta [`tools/seed`](../tools/seed/src/cli.ts) (plan, 9.6).

## Condición antes de cualquier despliegue real

**La validación con la comunidad de qué información es pública va antes de cualquier despliegue real.** Sin ella no se da de alta el territorio ni se registra en él ningún comercio.

- **Qué se valida:** la tabla del paso 1, es decir, qué dato de cada comercio y del territorio queda a la vista de cualquiera.
- **Con quién:** con la comunidad del territorio, comercios y residentes.
- **Cuándo:** antes del alta, porque después no hay vuelta atrás. Lo publicado en cadena no se borra.
- **Qué queda:** por escrito, junto al despliegue, lo que se acordó, con quién y cuándo.

Lo que el Pool exige para registrar un comercio no se puede omitir: la dirección, la categoría y la celda. Si la comunidad decide que alguno de esos datos no debe ser público, ese territorio no se despliega mientras no cambie el contrato. El nombre sí es opcional.

El plan no define "despliegue real". Este protocolo lo lee así: es real todo despliegue en el que se registra un comercio que existe, con su dueño detrás, **en cualquier red**, porque lo que publica queda en una cadena pública aunque sea testnet. No lo son:

- el fixture de la demo, con comercios inventados que no tienen a nadie detrás;
- el comercio de prueba que registra desde la app quien hace la demo, con datos inventados.

Para el territorio de la demo esta validación no se ha hecho.

## 1. Quién decide qué es público

Todo lo que se registra en el Pool es público. Cualquiera lo lee de la cadena: en el estado del contrato y en la transacción que lo registró. Aunque el comercio se dé de baja, la transacción y sus eventos siguen ahí. Detalle de cada función y evento en la [referencia del Pool](contracts/reference.md#pool).

| Dato | Dónde queda | Quién lo decide |
|---|---|---|
| Nombre del territorio | En el Pool (`register_territory`) y en el evento `territory_registered` | El operador, con la comunidad |
| Polígono del territorio | En ninguna cadena: solo en el fixture y donde lo use quien dibuje el mapa | El operador, con la comunidad |
| Dirección del comercio (`G…` o `C…`) | En el Pool y en sus eventos | El comercio, al crear su wallet |
| Nombre del comercio | En el Pool y en la transacción, si se da: es opcional. El evento no lo lleva | El comercio, en la app, con el aviso de que será público |
| Categoría | En el Pool y en el evento `merchant_registered` | El comercio, de la lista de la app |
| Celda (`lat_e3`, `lng_e3`) | En el Pool y en el evento `merchant_registered` | El comercio. Elige un punto en el mapa, el teléfono lo redondea a la milésima de grado y la pantalla muestra la celda, no el punto |
| Consentimiento | El hash del manifiesto que aceptó, en el Pool y en el evento | El comercio lo acepta en la app. Qué dice y cómo se publica una versión nueva: [consent/README.md](consent/README.md) |

El relayer guarda el nombre y las coordenadas de un comercio solo en el sobre de su transacción, hasta que la tarea se borra (24 h después de terminar), y no los escribe en sus logs ni en su auditoría ([inventario de datos del relayer](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/data-inventory.md)).

En el fixture de la demo no hay comercios que decidan: los datos son inventados (nombres "de muestra", categorías de la lista de la app y celdas dentro de un polígono aproximado trazado a mano), y los revisa quien lanza la siembra.

## 2. El operador y sus llaves

"Operador" nombra dos cosas distintas, con claves y custodias distintas (plan, 4.1; [roles](contracts/roles.md)):

- **La cuenta del operador**, el rol en cadena. Es la cuenta que, entre otras cosas, registra territorios y comercios, da de baja comercios y emite y revoca credenciales donde el territorio no tiene admin propio. La nombra el despliegue: los constructores del Pool, Governance y Rewards la reciben ([`deploy-testnet.yml`](../.github/workflows/deploy-testnet.yml) la toma de la clave `OPERATOR_SECRET` del entorno `testnet`). Para cambiarla, el admin firma `set_operator` en esos tres contratos ([rotar el operador](contracts/roles.md#a-rotar-el-operador)) y el relayer pasa a firmar con la cuenta nueva ([runbook del relayer](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md#runbook-rotar-la-cuenta-del-operador-v2)). Su clave vive en el relayer, que firma por ella.
- **Las llaves del operador**, con las que una persona firma sus peticiones al relayer. Hay una por propósito, y una llave no sirve para otro: `invites` (invitaciones), `registry` (alta de territorios y baja de comercios) y `credentials` (revocar credenciales). El relayer solo guarda sus claves públicas, en `OPERATOR_KEYS`. Cómo se crean, se declaran, se retiran y qué hacer si una se compromete: [llaves del operador y sus propósitos](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md#llaves-del-operador-y-sus-propósitos).

Para sembrar hace falta una llave `registry`. Se crea con el CLI del relayer, como cuenta su documentación: `invites keygen` deja la clave secreta en un archivo nuevo e imprime la entrada pública, y en esa entrada se cambia el propósito a `"registry"` antes de ponerla en `OPERATOR_KEYS`. Quien tenga esa llave puede dar de alta territorios y **también dar de baja cualquier comercio**. Por eso:

- Para la siembra conviene una llave `registry` propia (por ejemplo `op-registro-siembra-2026-12`), distinta de la que usa una persona para las bajas.
- Si la siembra corre en GitHub, su clave (el contenido del archivo que dejó `keygen`) va en el secreto `RAIZ_REGISTRY_SECRET` del entorno `testnet`. Ese entorno, limitado a `main`, como pide `deploy-testnet.yml`, y si se quiere, con revisores obligatorios.
- Cuando la siembra termine, se puede retirar la llave en `OPERATOR_KEYS`. Retirarla no deshace lo que registró.

## 3. Dar de alta el territorio y sembrar sus comercios

### 3.1 Lo que tiene que existir antes

1. Los contratos de v2 desplegados (`deploy-testnet`) y el `deployments.json` de esquema 2 (`raiz-deployments/2`) en `main`.
2. El relayer que da de alta territorios (0.5.0) leyendo ese mismo `deployments.json`, con la llave `registry` activa en `OPERATOR_KEYS` y el hash del manifiesto de consentimiento vigente en `CONSENT_HASHES` ([la lista de consentimientos](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/deployment.md#la-lista-de-consentimientos-consent_hashes)). Sin ninguno en la lista, el registro de comercios está apagado y responde `404`.
3. El fixture del territorio, revisado (paso 3.2).

### 3.2 El fixture

Un archivo `fixtures/<slug>.<red>.json` con el esquema `raiz-territory-fixture/1`. El lector de `tools/seed` es estricto y para antes de tocar la red si algo no cuadra:

- `territory.slug`: el nombre corto, en minúsculas y guiones. `territory.id` es `SHA-256("raiz/territory/<slug>")` en hex (plan, 4.6); el de `la-candelaria` es `32371b845c1dfcd76314af492b3ac3690b86f06978f354708891982fbc1571c8`.
- `territory.name`: el nombre que se verá, de 2 a 40 caracteres.
- `territory.polygon`: pocos vértices, en milésimas de grado enteras, y `polygonNote` dice de dónde sale. El de la demo es aproximado, trazado a mano; no es el límite oficial de la localidad.
- `merchants`: cada uno con su dirección `G…`, un nombre de 2 a 40 caracteres, una categoría `Symbol` (`^[A-Za-z0-9_]{1,32}$`; la app de hoy rotula `cafe`, `restaurante`, `artesania`, `tienda`, `cultura`, `hospedaje` y `otro`, en [`MerchantCategory`](../android/app/src/main/java/com/raiz/app/data/model/Merchant.kt)) y su celda (`latE3`, `lngE3`). La celda tiene que caer dentro del polígono con cualquier regla de redondeo: se comprueba el cuadrado de ±1 milésima alrededor del punto. Es más estricto de lo que hace falta: la app redondea a la milésima más cercana ([la regla](consent/README.md#la-celda-de-la-ubicación)), así que la posición real está, como mucho, a media milésima del punto en cada eje. No puede haber dos direcciones iguales ni dos comercios en la misma celda.
- `notice`: qué son esos datos y qué no se puede hacer con ellos.

Los comercios del fixture de la demo son **de muestra**: sus direcciones salen de pares de llaves generados en memoria y descartados, y nadie tiene su clave secreta. Se ven en el mapa y en la cadena, pero ninguno puede crear la trustline ni cobrar. Un pago de prueba se le hace a un comercio que su dueño registró desde la app. Una dirección así se genera, sin guardar la clave secreta, con:

```sh
cd tools/seed && npm ci --ignore-scripts
node --input-type=module -e 'import { Keypair } from "@stellar/stellar-sdk"; console.log(Keypair.random().publicKey());'
```

El registro de comercios del relayer tiene, por defecto, un cupo de 10 al día (UTC) por IP y de 20 al día en total, compartido con los registros que llegan desde la app ([límites y cupos del relayer](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/api.md#límites-y-cupos)). Una siembra tiene que caber en una pasada: por eso un fixture lleva como mucho 10 comercios, y el de la demo, nueve. Si ese día el cupo ya se gastó en parte, la siembra para con `429` y al día siguiente sigue donde se quedó (paso 3.4).

### 3.3 Simular

Sin red ni variables de entorno: lee el fixture y `deployments.json`, y dice qué peticiones haría y con qué `idempotency-key`. Hace falta Node 24, el de `tools/seed/.nvmrc`.

```sh
cd tools/seed
npm ci --ignore-scripts
node src/cli.ts --consent <sha256 del manifiesto> --dry-run
```

Con el `deployments.json` de v1 la simulación para: la siembra necesita el de esquema 2.

### 3.4 Sembrar

En GitHub: **Actions → seed-territory → Run workflow**, desde `main`, con el SHA-256 del manifiesto ([`seed-territory.yml`](../.github/workflows/seed-territory.yml); su cabecera dice qué secreto y qué variables tiene que tener el entorno `testnet`). Si hubo algo nuevo, abre un PR con la evidencia.

En local, con las tres variables. La clave sale del archivo de `keygen` y no se escribe en la línea de órdenes:

```sh
cd tools/seed
export RAIZ_RELAYER_URL=https://<relayer de testnet>
export RAIZ_REGISTRY_KEY_ID=op-registro-siembra-2026-12
export RAIZ_REGISTRY_SECRET="$(cat ~/raiz-registro-siembra.secret)"
node src/cli.ts --consent <sha256 del manifiesto>
```

Lo que hace:

1. Lee `/v1/health` y, antes de firmar nada, comprueba que el relayer es el de `deployments.json`: la red, el esquema 2, el Pool, la cuenta por la que firma y la audiencia, que tiene que ser `<red>:<operador>`.
2. Da de alta el territorio con `POST /v1/operator/territories`, firmada con la llave `registry`.
3. Registra cada comercio con `POST /v1/register-merchant` (esquema 2), con una `idempotency-key` que sale del Pool, del territorio, de la dirección y del cuerpo: la misma en cada pasada.

Cada comercio sale en el resumen como `registrado`, `ya estaba` o `falta`, con su dirección y su `txHash`; nunca su nombre ni sus coordenadas. La evidencia de cada pasada que registró algo queda en `evidence/e3/seed/`.

Se puede correr las veces que haga falta:

- Lo que ya está registrado responde `409` y sale como `ya estaba`.
- Dentro de las 24 h del diario del relayer, un reenvío recibe en cambio la respuesta guardada, con el mismo `txHash`. Sale como `ya estaba` si ese `txHash` consta en la evidencia de una pasada anterior (en `evidence/e3/seed/` de la rama desde la que se corre); si no, sale como `registrado` otra vez.
- `503 TX_TIMEOUT` o `TX_OUTCOME_UNKNOWN`: reintenta a los 5, 15, 30 y 60 s con la misma petición (cada comercio, con la misma `idempotency-key`; el alta del territorio, con el mismo cuerpo y firmada de nuevo). Así el relayer no firma otra transacción mientras no sepa qué pasó con la primera. Si sigue igual, para. Un `TX_OUTCOME_UNKNOWN` lo cierra quien opera el relayer ([una tarea en revisión](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md#runbook-una-tarea-en-revisión)).
- `429`: el cupo del día se acabó. Para, dice cuántos faltan y sale con 3; al día siguiente sigue donde se quedó.
- Cualquier otro error para con el código del relayer y dice qué revisar.

Lo que la siembra no comprueba: si un territorio que ya estaba tiene el nombre del fixture (el Pool no lo cambia), ni si un comercio que ya estaba tiene sus datos. Lo dice la cadena.

## 4. Códigos de invitación para los residentes

Los residentes entran con un código de invitación que emite el operador con su llave `invites`, y que la app canjea por la credencial. Cómo se pone en marcha la llave, cómo se emiten, se consultan y se revocan los códigos, y qué hacer si la llave se compromete: [invitaciones](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md#invitaciones) en la documentación del relayer, y el [formato del código](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/invite-code.md).

El código es al portador y no prueba control de la dirección. Quien lo tenga, lo canjea.

## 5. Qué acepta cada comercio

El comercio acepta el **manifiesto de consentimiento vigente**, que la app le muestra antes de registrarlo y que no se puede saltar. El texto, sus versiones y cómo se calcula su hash están en [consent/README.md](consent/README.md). En cadena queda el SHA-256 del manifiesto que aceptó, y el relayer solo acepta los hashes de `CONSENT_HASHES`.

Con cualquier versión, lo que el comercio acepta incluye cuatro cosas: que su nombre, si lo da, es público; que su posición se publica como una celda de unos 111 m; que lo publicado en cadena no se borra aunque se dé de baja; y que el consentimiento lo afirma el operador, no lo prueba una firma suya.

Los comercios del fixture se registran con el hash que recibe `--consent`. Detrás de ellos no hay nadie que consienta: en cadena, ese hash solo dice qué texto habría aceptado un comercio real. Si se quiere distinguir, se puede publicar un manifiesto propio para datos de muestra, con su hash en `CONSENT_HASHES`, y la siembra lo usa igual.

## 6. Cómo se da de baja un comercio

- **El propio comercio**, firmando `deregister_merchant` con su wallet. No pasa por el relayer. La app todavía no ofrece esta opción: hoy hay que llamar al contrato con otra herramienta, o pedírselo al operador.
- **El operador**, con una petición firmada por una llave `registry`: [dar de baja un comercio](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md#dar-de-baja-un-comercio-v2) en la documentación del relayer.

Después de la baja no se le puede pagar y no aparece en la lista, pero lo ya publicado en cadena sigue ahí. Un comercio dado de baja se puede registrar otra vez, y es también la forma de cambiar sus datos: el Pool no sobrescribe un comercio que existe.

Dos cosas propias de la siembra:

- Los comercios de muestra no tienen wallet con clave: solo el operador puede darlos de baja.
- Si se da de baja un comercio del fixture, hay que **quitarlo también del fixture**. La siembra registra lo que falta, y lo volvería a registrar en la siguiente pasada.
