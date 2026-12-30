# Guion del pago sin señal, con dos teléfonos

> **No lista para producción; no apta para pagos con valor real; sin auditoría de seguridad; solo testnet.**

Un teléfono paga y el otro cobra, los dos en modo avión. Después vuelve la señal, y lo prometido se cobra en testnet. El test [`abrir, pagar, cobrar y reembolsar con dobles`](../android/app/src/test/java/com/raiz/app/data/pocket/PocketJourneyTest.kt) hace el mismo recorrido con una red de mentira. Aquí las llaves, las cámaras y la red son de verdad.

De cada paso se anota el hash de su transacción, o por qué no tiene. De los pasos 3, 4, 6, 7, 9, 12, 13 y 14 se guarda además una captura en el momento, porque algunas pantallas no se repiten: el QR desaparece cuando el pago se cobra. Al final se anota lo que no funcionó en cada teléfono.

Los textos entre comillas son los de la app en español. En un teléfono en otro idioma salen en inglés. Los decimales llevan coma o punto según la región del teléfono: aquí van con coma.

## Antes de empezar

- **Dos teléfonos conectados por USB a un PC con Windows.** El que paga necesita Android 12 y las llaves en su hardware. Al que cobra le basta Android 8.0, o Android 9 con la 0.6.0-beta.1.
- **El APK del Release en los dos**, comprobado como dicen sus notas.
- **Quien paga, con 28,56 USDC libres.** Es lo que se bloquea para dos pagos de hasta 14 USDC, con su aporte. Una cuenta nueva pide 30 de prueba en Inicio. Si ya había separado dinero y gastó esos pagos, en el paso 3 toca antes "Separar dinero otra vez".
- **Quien cobra, con su cuenta registrada como comercio** y lista para recibir USDC.
- **Una tercera cuenta con XLM en el PC**, que no sea de ninguno de los dos, para [cobrar desde una terminal](https://github.com/JuanWimmin/raiz-relayer/blob/f68d3a1db6618879e5ee883b7557f222fb615070/docs/operations.md#cobrar-un-sobre-desde-una-terminal). Abajo se llama `cobrador`.
- **Cuentas de frase semilla, no de passkey.** La hoja de passkeys del sistema enseña el correo de la cuenta de Google, y las capturas se publican.
- **Las herramientas del PC:** `adb` y `apksigner`, del SDK de Android, con `ANDROID_HOME`; el JDK 17; un Python con OpenCV (`pip install opencv-python-headless`); Node 24 y el repositorio del relayer con `npm.cmd ci` hecho; y la [CLI de Stellar](https://developers.stellar.org/docs/tools/cli).
- **Dos días.** Los pasos del 3 al 13 van seguidos: con lo que se separa en el 3 se puede pagar durante unas 19 horas. El 14 va unas 72 horas después del 3.

Los teléfonos se miran desde el PC con dos programas. Ninguno guarda su número de serie ni toca la app:

- [`scripts/device-evidence.ps1`](../scripts/device-evidence.ps1) anota el modelo, la versión de Android, lo que el teléfono dice de su almacén de llaves y el SHA-256 de la app instalada, que tiene que ser la del Release.
- [`scripts/pocket-devices.ps1`](../scripts/pocket-devices.ps1) comprueba que los dos teléfonos están sin red y lee el QR de la pantalla del que paga.

## Los pasos

Las órdenes del PC están [más abajo](#las-órdenes-del-pc).

| # | Dónde | Qué se hace | Qué tiene que pasar |
|---|---|---|---|
| 1 | PC | `device-evidence.ps1` con cada teléfono | La app instalada es la del Release |
| 2 | Los dos, si tienen Android 12 | La prueba de la segunda firma, [`SecondSignatureTest`](../android/app/src/androidTest/java/com/raiz/app/data/pocket/SecondSignatureTest.kt), con otro nombre de app | La primera firma vale y la segunda falla. Se anota con qué error |
| 3 | Paga | Con internet, en Inicio, "Pagar sin señal · Mis sobres". Tope 14, dos pagos y "Separar 28,56 USDC" | "Listo para pagar sin señal", con "Nivel A" o "Nivel B". Ese nivel es lo que decidió el verificador del relayer sobre esas llaves |
| 4 | Cobra | Con internet, abrir la app y entrar en Cobros | "Este teléfono puede comprobarlos hasta mañana a las…" |
| 5 | Los dos | Modo avión. En el PC, `pocket-devices.ps1 -Offline` | Ninguno tiene el wifi encendido ni una red activa |
| 6 | Paga | "Pagar sin señal", el comercio de la lista guardada, 12,5, con "Aportar al territorio" encendido, y "Firmar y mostrar el QR" | El QR, con "y 0,25 USDC de aporte al territorio" y "Es una promesa firmada" |
| 7 | Cobra | "Escanear un pago sin señal", comparar el monto y "Aceptar 12,5 USDC". Después, escanear el mismo QR otra vez | Queda por cobrar, y no con las ventas. La segunda vez, "Ya habías aceptado este pago" |
| 8 | Paga | Otro pago, de 3,2 y con el aporte apagado. En el PC, `pocket-devices.ps1 -Envelope`. El comercio no lo escanea | El PC lee el QR de la pantalla |
| 9 | Cobra | Quitar la app de recientes. Después, quitar el modo avión y esperar un minuto sin abrirla | La cuenta del comercio recibe los 12,5 en testnet, y la transacción la envía la cuenta de RAÍZ, que paga la comisión de la red. Al abrir la app, en "Últimos cobros" de Cobros hay uno más, de 12,5 USDC. Al tocarlo se abre su transacción |
| 10 | PC | `raiz-relayer redeem` con el segundo pago y la tercera cuenta | El comercio lo recibe, y la transacción es de la tercera cuenta |
| 11 | PC | Llamar otra vez a `pocket.redeem` con el primer pago, directamente al contrato | Lo rechaza con el error 608, `KeyUsed`. Si falla al simularlo, no hay transacción |
| 12 | Los dos | El que cobra se reinicia, abre la app con internet y vuelve al modo avión. El que paga, que sigue sin señal, abre el pago de 12,5 en "Mis sobres". El que cobra escanea ese QR | "Ya habías aceptado este pago", ahora con "Cobrado": lo recuerda después de reiniciar. "Ver cómo va" dice en qué ledger se cobró, el mismo de la transacción del paso 9 |
| 13 | Paga | Quitar el modo avión, abrir "Mis sobres" y tocar cada pago | Los dos salen como "Cobrado". Al tocarlos se ve cuánto recibió el comercio y el aporte que puso el contrato: 0,25 USDC en el de 12,5, y cero en el de 3,2 |
| 14 | Paga | Unas 72 horas después del paso 3, "Recuperar 12,61 USDC" | Lo que sobró vuelve a la cuenta |

Si en el paso 3 sale "No puedes pagar con este bolsillo", el verificador rechazó las llaves de ese teléfono. Se anota, y los teléfonos cambian de papel desde el paso 3. Lo separado se recupera a las 72 horas.

Si en el paso 9 no se cobra hasta abrir la app, se anota también. Algunos fabricantes borran el trabajo pendiente de una app cuando alguien la cierra.

En el paso 10 no sirve repetir `raiz-relayer redeem` para probar que una llave no paga dos veces: si el pago ya está cobrado, contesta que sí, con la transacción de antes. Por eso el 11 va directo al contrato.

El nivel del paso 3 y el resultado del 2 son dos cosas. El primero dice qué prometen los certificados del teléfono. El segundo, qué hace.

## Las órdenes del PC

Valen igual en PowerShell y en Git Bash, y van desde la carpeta de este repositorio menos donde se dice otra. `<paga>` y `<cobra>` son los números de serie que da `adb devices`. No se publican.

**Paso 1**, con cada teléfono:

```bash
powershell -ExecutionPolicy Bypass -File scripts/device-evidence.ps1 -Serial <paga> -Out ../guion/paga -Apk <el APK del Release>
powershell -ExecutionPolicy Bypass -File scripts/device-evidence.ps1 -Serial <cobra> -Out ../guion/cobra -Apk <el APK del Release>
```

**Paso 2**, con cada teléfono, y uno solo conectado cada vez. Las líneas `raiz.…` de la salida son su informe. Las dos últimas órdenes quitan las apps de la prueba:

```bash
cd android
./gradlew :app:installDebug :app:installDebugAndroidTest "-Praiz.debug.suffix=.prueba"
adb shell am instrument -w -r com.raiz.app.prueba.test/androidx.test.runner.AndroidJUnitRunner
adb uninstall com.raiz.app.prueba.test
adb uninstall com.raiz.app.prueba
```

**Pasos 5 y 8:**

```bash
powershell -ExecutionPolicy Bypass -File scripts/pocket-devices.ps1 -Offline -Out ../guion/sin-red.json
powershell -ExecutionPolicy Bypass -File scripts/pocket-devices.ps1 -Envelope -Serial <paga> -Out ../guion/segundo-pago.txt
```

**Paso 10**, desde la carpeta del relayer:

```bash relayer
npm.cmd run -s cli -- redeem --envelope <la ruta de segundo-pago.txt> --source cobrador
```

**Paso 11.** La primera orden enseña los seis argumentos con los que se cobró el primer pago, y la segunda los repite:

```bash
stellar tx fetch --hash <la transacción del paso 9> --network testnet --output json-formatted
stellar contract invoke --id CB3DKXZDCHI4PPX2FOPRXAEOJ3CJMDJ6EPXOURMI7H7ZAYRKWWHCKKZ3 --source-account cobrador --network testnet -- redeem --pocket_id <identificador> --key_index 0 --merchant <comercio> --amount 125000000 --contribute true --signature <firma>
```

## Resultados

Con la [`v0.6.0-beta.1`](https://github.com/JuanWimmin/Protocolo_Raiz/releases/tag/v0.6.0-beta.1), entre un teléfono y una tableta: [el informe](../evidence/s3/d3/device/README.md).
