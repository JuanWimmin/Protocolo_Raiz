# Lista de punta a punta de la candidata

> **No lista para producción; no apta para pagos con valor real; sin auditoría de seguridad; solo testnet.**

El recorrido completo de la app en un teléfono de verdad y con una cuenta nueva, desde instalarla hasta que el fondo del territorio paga una propuesta. Cada paso deja el hash de su transacción y la versión de la app con la que se hizo. Es la lista de la versión candidata, `v0.5.0-rc.1`.

Los textos entre comillas son los de la app en español. En un teléfono en otro idioma salen en inglés.

## Antes de empezar

- **Un teléfono con Android 8.0 o posterior.**
- **El APK del Release**, comprobado como dicen sus notas. Si en el teléfono hay una 0.4.0, hay que desinstalarla, y con ella se va su wallet ([notas de la 0.5.0](notas-0.5.0.md#cómo-se-instala)).
- **Un código de invitación** de quien opera La Candelaria ([cómo se emite](onboarding-territorio.md)).
- **Una cuenta de frase semilla, no de passkey.** La hoja de passkeys del sistema enseña el correo de la cuenta de Google, y la grabación se publica.
- **Dos momentos.** Los pasos 1 a 8 se hacen de una vez. El 9, al menos tres días después, porque es lo mínimo que dura una votación. Si entre medias sale otra versión, se instala encima y la wallet sigue.

La grabación y los datos del teléfono los saca [`scripts/device-evidence.ps1`](../scripts/device-evidence.ps1) desde Windows, con el teléfono conectado por USB: modelo, versión de Android y SHA-256 del APK instalado, que tiene que ser el del Release. No guarda el número de serie. Su cabecera trae la orden, con `-Out evidence\e4\device`, `-Apk` y `-Record`.

## Los pasos

| # | Qué se hace | Qué tiene que pasar |
|---|---|---|
| 1 | Instalar el APK del Release y abrir la app | La primera pantalla dice "Solo testnet, sin auditoría, no apta para dinero real." |
| 2 | "Crear cuenta", "Con frase semilla", apuntar las 12 palabras, "Ya las guardé en un lugar seguro" y "Continuar". Después, "Soy pagador" | Se abre Inicio, con los tres pasos para activar la cuenta |
| 3 | "Fondear con friendbot", "Activar trustline" y "USDC demo (Blend) · relayer" | El saldo llega a 20 USDC |
| 4 | Mapa. Si Android pide la ubicación, vale "No permitir". La Candelaria, un cuadro verde, "Pagar aquí". Escribir 5, con "Aportar al territorio" encendido, y "Confirmar pago" | Antes de confirmar, "Total a pagar" es 5,1 USDC. El recibo dice Precio 5, Aporte 0,1 e Interruptor "Encendido" |
| 5 | Lo mismo con "Aportar al territorio" apagado | "Total a pagar" es 5 USDC. El recibo no lleva aporte y dice "Apagado" |
| 6 | Perfil, Configuración, "Tengo un código de invitación", escribir el código y "Canjear código" | "¡Ya eres residente!" y "La credencial ya figura en la red." |
| 7 | "Ver propuestas" y el botón "+". Una descripción, monto 0,05, de beneficiario un comercio de muestra (abajo está su dirección) y **3 días**, porque el formulario propone 7. "Publicar propuesta" | Bajo el monto, "La propuesta pedirá 0,05 USDC". Al publicar, "¡Propuesta publicada!", con su número |
| 8 | "A favor" en esa propuesta | "Tu voto quedó on-chain" y "Quórum alcanzado" |
| 9 | Tres días después, "Ejecutar con la tesorería" | "Ejecutada: la tesorería pagó al beneficiario." En Transparencia sale la ejecución, con el enlace a su transacción |

El monto del paso 7 cabe en lo que aportó el paso 4. Los comercios de muestra pueden cobrar, pero nadie puede mover lo que reciben: es USDC de prueba que se queda ahí.

La app enseña los comercios por su nombre, así que la dirección del beneficiario se copia de aquí. La de Café de muestra Uno es `GB4GD6OUXEO753CZBLVZWL3T36YES5ZITGNUCN4J5Z5IAN54WKE4VUTM`. Las demás están en [el fixture de La Candelaria](../fixtures/la-candelaria.testnet.json).

El quórum es el 30 % de los residentes que había al crear la propuesta, redondeado hacia arriba. Con tres o menos basta el voto del paso 8. Con más hacen falta otros votos, de personas que ya fueran residentes antes de crearla. Sin "Quórum alcanzado", el paso 9 no se puede hacer.

Después del paso 9, la ejecución se añade a [`execution_hashes.json`](../android/app/src/main/assets/execution_hashes.json), que viaja con la app. La red olvida el evento a los siete días, y un teléfono recién instalado no tiene otro sitio de donde sacar el enlace.

## Resultados

Los nueve pasos se hicieron en un Motorola moto g04 con Android 14. Las capturas, los datos del teléfono y lo que no se probó están en [`evidence/e4/device`](../evidence/e4/device/README.md). La votación dura al menos tres días, así que el paso 9 ejecutó la propuesta de la pasada con la beta.

| # | Versión de la app | Fecha (UTC) | Transacción |
|---|---|---|---|
| 1 | 0.5.0-rc.1 | 2026-12-18 20:57 | no tiene |
| 2 | 0.5.0-rc.1 | 2026-12-18 20:57 | no tiene |
| 3 | 0.5.0-rc.1 | 2026-12-18 20:58 | cuenta [`7ff9b91e…e4dfa2`](https://stellar.expert/explorer/testnet/tx/7ff9b91ee7bc543f1186e0e89fe909fa11fce4e7c62475ac08df465517e4dfa2), línea de confianza [`9f2b2607…1b56dc`](https://stellar.expert/explorer/testnet/tx/9f2b26073e9c33053c0a6ee4b80b1d38066ad0d1c14c929fbc55c1e5021b56dc), saldo [`9e3d0eb0…c0b3df`](https://stellar.expert/explorer/testnet/tx/9e3d0eb04c8df6a75a78750b3b8b0f7257bb608875decc7662ed1ff818c0b3df) |
| 4 | 0.5.0-rc.1 | 2026-12-18 21:08 | [`b77e9039…c884e9`](https://stellar.expert/explorer/testnet/tx/b77e9039f7bd50f6f4d6cc3e3efda54157da742c651e9a35eae3a97c34c884e9) |
| 5 | 0.5.0-rc.1 | 2026-12-18 21:10 | [`be867bcf…54d009`](https://stellar.expert/explorer/testnet/tx/be867bcff5de568dd03e6e3983edc8658fc5f54e14d5ef8df610d0405354d009) |
| 6 | 0.5.0-rc.1 | 2026-12-18 21:11 | [`eba7f5d2…eb57c4`](https://stellar.expert/explorer/testnet/tx/eba7f5d263a9e9c90908db9946078a4684bcf53d601138da93f3a37329eb57c4) |
| 7 | 0.5.0-rc.1 | 2026-12-18 21:12 | [`e82eade3…bbb3af`](https://stellar.expert/explorer/testnet/tx/e82eade3f669d03c813cbcf2452a6f3b2a8cd84a071eb693cd7f74245bbbb3af) |
| 8 | 0.5.0-rc.1 | 2026-12-18 21:12 | [`56cd9a2a…ab727e`](https://stellar.expert/explorer/testnet/tx/56cd9a2a7e6358da27a346b43b5680058084a13962de9acc4994eb2dbfab727e) |
| 9 | 0.5.0-rc.1 | 2026-12-27 00:50 | [`c5fb34ab…c105c1`](https://stellar.expert/explorer/testnet/tx/c5fb34abf9d13d5d14718b6bec03c6869e4aeac27b9b4463cefb8e583cc105c1). Es la propuesta #2, la que se creó con la 0.5.0-beta.1 el 2026-12-17 16:41 ([`3c5ab272…95c5e7`](https://stellar.expert/explorer/testnet/tx/3c5ab27254b80c0e48421a0413ac5ee5473c22c8d5a2bf95b1ebc6d82095c5e7)) y se votó ese día ([`eee0001c…5f591d`](https://stellar.expert/explorer/testnet/tx/eee0001c7f4190b96f373192e68fc6a69c466137b5dfc398bc29336d435f591d)) |

La app enlaza la transacción de cada pago, propuesta, voto y ejecución en Stellar Expert. Las del paso 3 salen en la página de la cuenta, y la del paso 6, en la del contrato Governance, porque la firma quien opera el relayer.
