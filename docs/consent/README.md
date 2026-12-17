# Consentimiento del registro de comercio

Un comercio se registra en RAÍZ con el hash del consentimiento que aceptó en la app. Ese hash queda
en cadena, en los datos del comercio (`MerchantData.consent`) y en el evento `merchant_registered`
del Pool, y el relayer solo registra comercios cuyo hash está en su lista `CONSENT_HASHES`. Esta
carpeta es la fuente de esos textos.

## Los archivos

| Archivo | Qué es |
|---|---|
| `merchant-v1.es.md` | El texto de la versión 1, en español |
| `merchant-v1.en.md` | El mismo texto, en inglés |
| `merchant-v1.json` | El manifiesto de la versión 1: su versión y el SHA-256 de cada texto |

La app lleva una copia byte a byte de los tres archivos de la versión vigente en
`android/app/src/main/assets/consent/`, y solo de esa versión. Muestra el texto en el idioma de la
app (en un idioma que el consentimiento no tiene, el inglés) y manda en el registro el SHA-256 del
manifiesto. `.gitattributes` deja los archivos de esta carpeta y su copia con fin de línea LF, para
que el hash sea el mismo en un checkout de Windows y en uno de Linux.

El texto dice lo que pide el plan (9.4, "Consentimiento", y la línea 1230): qué queda público en la
cadena y para siempre; que el consentimiento lo afirma el operador al registrar y no lo prueba una
firma del comercio; cómo se da de baja el comercio, él solo desde su wallet o el operador, y que la
baja no borra lo ya publicado. Las dos versiones dicen lo mismo.

## La forma canónica

El hash se calcula sobre los bytes de los archivos, así que un cambio invisible (un fin de línea, un
espacio al final, una tilde compuesta de otra forma) da otro hash. Por eso los archivos tienen una
forma fija, que comprueba `MerchantConsentTest`.

**Los textos** (`merchant-v<n>.<idioma>.md`):

- UTF-8 sin BOM, en Unicode NFC.
- Fin de línea LF, sin tabuladores ni espacios al final de una línea, y un solo salto de línea al
  final del archivo.
- Solo el Markdown que la app sabe mostrar (`ConsentMarkdown`): un título `# ` en la primera línea y
  ningún otro, secciones `## `, elementos de lista que empiezan por `- ` y párrafos. Una línea en
  blanco separa los bloques. Nada de negrita, cursiva, enlaces, código, tablas, citas, listas
  numeradas ni HTML: ninguno de los caracteres `*`, `` ` ``, `[`, `]`, `<`, `>`, `|`, `\`, `&` y
  `~`, y un `_` solo entre letras o cifras (`deregister_merchant`).
- Los dos idiomas tienen los mismos bloques en el mismo orden, y las mismas cifras y los mismos
  identificadores.

**El manifiesto** (`merchant-v<n>.json`):

- Tres claves: `id` (siempre `raiz-merchant-consent`), `sha256` (un objeto con el SHA-256 de los
  bytes de cada texto en hexadecimal en minúsculas, con el idioma como clave) y `version` (un
  entero).
- Solo ASCII imprimible; claves ordenadas; una clave por línea; sangría de dos espacios; `": "`
  entre clave y valor; fin de línea LF, y un salto de línea al final. Es la salida de
  `json.dumps(manifiesto, indent=2, sort_keys=True) + "\n"` en Python:

```json
{
  "id": "raiz-merchant-consent",
  "sha256": {
    "en": "<SHA-256 de merchant-v1.en.md>",
    "es": "<SHA-256 de merchant-v1.es.md>"
  },
  "version": 1
}
```

## El hash que va en cadena

Es el SHA-256 de los bytes del manifiesto, en 64 caracteres hexadecimales en minúsculas. Como el
manifiesto lleva el hash de cada texto, cubre los dos idiomas: un comercio que leyó el texto en
español y otro que lo leyó en inglés mandan el mismo hash. Se calcula así, desde la raíz del repo:

```bash
sha256sum docs/consent/merchant-v1.json   # la primera columna es el hash
```

El de la versión 1 es `d5557e806d4d67321451e89df8906b18ed92b007e3bd41726b51dca1d2ec69e8`.

## Una versión nueva

Un texto publicado no se cambia nunca: su hash está en cadena, en cada comercio que lo aceptó.
Cambiar algo, aunque sea una coma, es publicar una versión nueva:

1. Escribir `merchant-v<n+1>.es.md` y `merchant-v<n+1>.en.md` en la forma canónica. Los archivos de
   las versiones anteriores se quedan como están.
2. Escribir `merchant-v<n+1>.json` con `version` igual a `n+1` y el SHA-256 de cada texto, en la
   forma canónica.
3. Calcular el hash del manifiesto nuevo con `sha256sum`.
4. En la app: copiar los tres archivos nuevos a `android/app/src/main/assets/consent/` y borrar de
   ahí los de la versión anterior; poner `MerchantConsentSource.CURRENT_VERSION` a `n+1`, y añadir
   la línea `n+1 to "<hash>"` al registro de versiones (`published`, en
   `android/app/src/test/java/com/raiz/app/data/consent/MerchantConsentTest.kt`), sin tocar las
   que ya están.
5. El operador añade el hash nuevo a `CONSENT_HASHES` (ver abajo) antes de que llegue a los
   teléfonos la app que lo manda.

**Lo que falla si no se hace así.** `MerchantConsentTest` lleva el registro de versiones: cada
versión publicada con el hash de su manifiesto, y una versión nunca cambia de hash.

- Si un texto cambia y su manifiesto no, el SHA-256 del texto deja de casar con el del manifiesto.
- Si además se rehace el manifiesto, su hash deja de casar con el del registro. La línea del
  registro no se cambia: el test pide una versión nueva.
- También falla con un manifiesto sin su línea en el registro, una línea sin manifiesto, una copia
  de la app distinta de esta carpeta, un archivo fuera de la forma canónica o una app que no
  muestra la última versión publicada.

El workflow `android` (`.github/workflows/android.yml`) corre ese test en cada PR que toca
`android/` o esta carpeta.

## `CONSENT_HASHES` en el relayer

Con un despliegue de esquema 2, el relayer solo registra un comercio si el `consent` del cuerpo
está en su variable `CONSENT_HASHES`: hashes de 64 caracteres hexadecimales, separados por comas o espacios.
Con la lista vacía, el registro de comercios está apagado (`404 NOT_FOUND`); con un hash que no está
en ella, `422 CONSENT_NOT_ALLOWED`. La app muestra un texto propio en cada caso. El detalle está en
[la guía de despliegue](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/deployment.md#la-lista-de-consentimientos-consent_hashes)
y en [la API](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/api.md) del relayer.

Lo que hace el operador:

- **Para abrir el registro**, pone en `CONSENT_HASHES` el hash de la versión que muestra la app (el
  de arriba) y reinicia el relayer.
- **Con una versión nueva**, añade su hash a la lista y reinicia. Si quita el de una versión
  anterior, el relayer deja de aceptar registros con ella, y las apps que aún la muestran reciben
  `422 CONSENT_NOT_ALLOWED`. Los comercios ya registrados no cambian.
- El relayer comprueba que el hash esté en la lista, no que el comercio haya aceptado el texto: eso
  lo afirma el operador al registrar, como dice el propio texto.

## La celda de la ubicación

El texto promete que sale del teléfono la celda y no el punto. La app redondea la posición a la
milésima de grado en el momento de elegirla, tocando el mapa o buscando una dirección
(`android/app/src/main/java/com/raiz/app/data/model/v2/GeoCell.kt`), y no guarda la posición sin
redondear. La regla:

1. Los grados se leen como el decimal más corto que escribe el `Double`: 10,4215 es 10,4215, y no el
   valor binario que guarda el `Double` (10,42149999999999998…).
2. La longitud se lleva a [−180, 180] sumando o restando vueltas de 360°.
3. Se redondea a la milésima más cercana, y **un empate se aleja del cero**: 10,4215 da 10,422;
   −75,5475 da −75,548; 0,0005 da 0,001, y −0,0005 da −0,001. El redondeo es simétrico: −x da la
   celda opuesta a la de x.
4. Una latitud fuera de [−90, 90], o un valor que no es finito, no tiene celda.

Al contrato y al relayer van `latE3` y `lngE3`, enteros en milésimas. `GeoCellTest` prueba la regla
con los bordes de celda, y los tests de `com.raiz.app.privacy` comprueban que ninguna coordenada con
más de tres decimales sale hacia un contrato o hacia el relayer.

## Retirar un consentimiento

Retirar el consentimiento es dar de baja al comercio con `deregister_merchant` del Pool: lo firma el
propio comercio desde su wallet (como `caller`) o lo pide el operador (`POST
/v1/operator/merchants/deregister` del relayer). La baja quita al comercio del estado del contrato:
deja de aparecer en la lista y no puede recibir pagos. No borra lo ya publicado: la transacción de
registro, sus eventos y los pagos siguen en el historial de la cadena. La app todavía no ofrece la
baja por el propio comercio.

El teléfono no guarda nada del registro: la aceptación, el nombre y la celda viven en el estado del
registro en curso y se pierden al salir de la pantalla.
