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

## Resultados

Cada fila se completa cuando se hace el paso.

| # | Versión de la app | Fecha (UTC) | Transacción |
|---|---|---|---|
| 1 | pendiente | pendiente | no tiene |
| 2 | pendiente | pendiente | no tiene |
| 3 | pendiente | pendiente | pendiente (son tres: cuenta, línea de confianza y saldo) |
| 4 | pendiente | pendiente | pendiente |
| 5 | pendiente | pendiente | pendiente |
| 6 | pendiente | pendiente | pendiente |
| 7 | pendiente | pendiente | pendiente |
| 8 | pendiente | pendiente | pendiente |
| 9 | pendiente | pendiente | pendiente |

La app enlaza la transacción de cada pago, propuesta, voto y ejecución en Stellar Expert. Las del paso 3 salen en la página de la cuenta, y la del paso 6, en la del contrato Governance, porque la firma quien opera el relayer.
