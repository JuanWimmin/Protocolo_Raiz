# Notas de RAÍZ 0.6.0

*English version [below](#in-english).*

## Qué trae

**Pagar sin señal.** Con internet separas dinero para uno o varios pagos. Después pagas en un comercio enseñando un código QR, aunque ninguno de los dos teléfonos tenga señal. El comercio lo comprueba en su teléfono y lo cobra cuando vuelve la conexión.

- **Es una promesa firmada, no dinero confirmado.** Lo dicen las dos pantallas. Solo pone "Cobrado" cuando hay una transacción confirmada en la red.
- **Cada pago gasta una llave que solo sirve una vez**, guardada en el hardware del teléfono. En algunos teléfonos es el hardware el que controla que no se use dos veces (nivel A); en otros, Android (nivel B). La app dice cuál es el tuyo, y el comercio lo ve antes de aceptar.
- **El aporte se decide antes de firmar**, como en los pagos con señal. Sin señal la cifra la calcula el teléfono, y la pantalla lo dice. Al cobrarse se ve la que puso el contrato.
- **Lo que no gastes lo recuperas con un toque**, unas 72 horas después de separarlo.
- **Otro teléfono con internet puede cobrarlo por el comercio.** El dinero le llega al comercio, no a quien lo escanea.
- **Cobrar no cuesta nada**, ni al comercio ni a quien le ayuda. La comisión de la red la paga RAÍZ. Si su servicio no contesta, el teléfono lo cobra igual, con XLM de prueba de una cuenta que crea para eso.

También cambian dos cosas en lo que ya había:

- **En un pago con señal, la app solo firma la cifra que te enseñó.** Si cambió, no paga y te lo dice.
- **La app ya no se fía de las autoridades de certificados que se añadan al teléfono**, solo de las que trae Android. En una red que revise el tráfico con un certificado propio, como la de algunas empresas, no se conecta.

Y cinco arreglos pequeños. Con el bloqueo encendido, girar el teléfono ya no pide la huella otra vez. Sin permiso para la cámara, la app dice cómo darlo. El lector de QR ya no se abre tumbado con el teléfono de pie. Si la red está saturada, la app lo vuelve a intentar antes de dar un error. Y sin señal, el perfil de un comercio ya dice que lo es.

Los contratos v2 y las cuentas son los mismos. El de los pagos sin señal, `pocket`, es nuevo y va aparte. Está en testnet como `v0.6.0-alpha.1`.

## Cómo se instala

Hace falta Android 8.0 o posterior. Para crear una wallet con passkey, Android 9 o posterior. Para pagar sin señal, Android 12 y un teléfono que guarde las llaves en su hardware; la app lo comprueba antes de separar nada.

1. **Si tienes la 0.5.0, la 0.5.1 o una de sus versiones de prueba**, se instala encima y conserva la wallet.
2. **Si tienes la 0.4.0, desinstálala primero.** Android no instala la 0.6.0 encima, porque cambió la llave que firma la app. Al desinstalarla se borra la wallet de ese teléfono. Antes:
   - Termina cualquier depósito que esté en curso.
   - Si tu wallet es de frase semilla, busca las 12 palabras que apuntaste al crearla. Son la única forma de recuperarla, y la app no las vuelve a enseñar.
   - Si tu wallet es de passkey, podrás volver a entrar con esa misma passkey.
3. Descarga en el teléfono el archivo `.apk` de esta página y ábrelo. Android te pedirá permiso para instalar apps de esa fuente. Desde un computador: `adb install <archivo>.apk`.

Antes de desinstalar esta versión, mira que no quede nada por cobrar en Cobros ni por recuperar en "Pagar sin señal · Mis sobres". Lo que falte por cobrar se pierde. Lo que tengas separado sigue en el contrato y solo puede volver a tu wallet, pero la app reinstalada no sabe pedirlo. Copia antes el identificador que enseña: con él lo puede pedir cualquiera, [llamando al contrato](protocol/pocket-envelope-v1.md#53-refund).

## Prueba rápida

Todo es dinero de prueba. Con un teléfono:

1. Abre la app. La primera pantalla dice "Solo testnet, sin auditoría, no apta para dinero real."
2. Toca "Crear cuenta" y "Con frase semilla". Apunta las 12 palabras, toca "Ya las guardé en un lugar seguro" y sigue. Cuando pregunte cómo usarás RAÍZ, elige "Soy pagador".
3. En Inicio, sigue los tres pasos: "Fondear con friendbot", "Activar trustline" y "USDC demo (Blend) · relayer". Llegan 30 USDC de prueba.
4. Abre el mapa. Si Android pide tu ubicación, puedes decir que no. Elige La Candelaria, toca un cuadro verde y "Pagar aquí". Escribe 1. Con "Aportar al territorio" encendido, "Total a pagar" es 1,02 USDC.
5. Toca "Confirmar pago". El recibo separa lo que recibió el comercio y el aporte, y enlaza la transacción en Stellar Expert.

El pago sin señal se prueba con dos teléfonos con esta versión. El segundo solo necesita internet y una cuenta cualquiera.

1. En el primero, con internet, toca "Pagar sin señal · Mis sobres" en Inicio. Deja un pago de hasta 26 USDC y toca "Separar 26,52 USDC". Si la app pide huella, rostro o PIN, autoriza. Puede tardar un minuto. Al acabar dice "Listo para pagar sin señal".
2. Pon ese teléfono en modo avión. Toca "Pagar sin señal", elige un comercio de la lista, escribe 1 y toca "Firmar y mostrar el QR".
3. En el segundo, toca "Escanear y pagar" en Inicio y apunta al QR. Dice "Este pago es para otro comercio". Toca "Cobrarlo para…", con el nombre del comercio. Cuando la red lo confirma, dice "Cobrado para…".
4. Quita el modo avión del primero y abre "Pagar sin señal · Mis sobres". El pago pasa a "Cobrado", con su transacción.

Para ver lo que ve un comercio sin señal, el segundo teléfono tiene que ser de un comercio registrado que haya abierto la app con internet ese día. En Cobros toca "Escanear un pago sin señal". Lo acepta sin conexión y lo cobra solo cuando vuelve. Registrarse publica tu cuenta como comercio en la cadena, y eso no se borra.

## Límites conocidos

- La lista completa está en [Límites de RAÍZ v2](limits.md). Conviene leerla antes de probar la app.
- Con el dinero que separas se puede pagar durante unas 19 horas. Lo que no gastes no se puede usar para otra cosa hasta que lo recuperas, unas 72 horas después de separarlo. La app enseña las horas.
- Quien tenga tu teléfono desbloqueado puede pagar con el dinero separado, también si tu wallet es de passkey. Para que cada pago pida huella, rostro o PIN, enciende "Bloqueo biométrico" en Perfil, en Configuración.
- Quien paga puede enseñar el mismo QR en dos cajas de un comercio que no tengan señal, y las dos lo aceptarían. Solo se cobra una vez.
- El comercio tiene un día y medio, más o menos, para cobrar un pago sin señal desde que se acaba el plazo para pagar. La app enseña la hora. Si no se cobra a tiempo, ya no vale.
- El cobro automático depende del teléfono: algunos cierran las apps para ahorrar batería. Para asegurarse, el comercio abre la app con internet antes de esa hora.
- Los pagos sin señal no dan puntos.
- Los comercios de La Candelaria son de muestra: cobran USDC de prueba y nadie puede moverlo.
- El USDC de prueba tiene un tope diario para todos. Si se agota, hay que esperar al día siguiente.
- "Depositar · anchor de prueba" usa un servicio de la Stellar Development Foundation, que a veces se queda sin USDC. Para probar los pagos bastan los 30 USDC del paso 3.
- Una propuesta se vota durante tres días como mínimo.

---

## In English

### What's new

**Paying offline.** While you have internet, you set money aside for one or more payments. Later you pay a merchant by showing a QR code, even if neither phone has a signal. The merchant checks it on their own phone and collects it when the connection is back.

- **It is a signed promise, not confirmed money.** Both screens say so. It only says "Collected" once a transaction is confirmed on the network.
- **Each payment uses up a key that works only once**, kept in the phone's hardware. On some phones the hardware makes sure it is not used twice (level A); on others, Android does (level B). The app tells you which one yours has, and the merchant sees it before accepting.
- **You decide on the contribution before signing**, as in online payments. Offline, the phone works out the figure, and the screen says so. When the payment is collected, you see the one the contract set.
- **You take back what you do not spend with one tap**, about 72 hours after you set it aside.
- **Another phone with internet can collect it for the merchant.** The money goes to the merchant, not to whoever scans it.
- **Collecting costs nothing**, neither to the merchant nor to whoever helps. RAÍZ pays the network fee. If its service does not answer, the phone collects it anyway, with test XLM from an account it creates for that.

Two things also change in what was already there:

- **In an online payment, the app only signs the figure it showed you.** If it changed, it does not pay, and tells you.
- **The app no longer trusts certificate authorities added to the phone**, only the ones that come with Android. On a network that inspects traffic with its own certificate, as some companies do, it does not connect.

And five small fixes. With the lock on, turning the phone no longer asks for your fingerprint again. Without permission to use the camera, the app says how to give it. The QR reader no longer opens sideways when you hold the phone upright. When the network is overloaded, the app tries again before showing an error. And offline, the profile of a merchant now says it is one.

The v2 contracts and the accounts are the same. The one for offline payments, `pocket`, is new and separate. It is on testnet as `v0.6.0-alpha.1`.

### How to install it

You need Android 8.0 or later. To create a wallet with a passkey, Android 9 or later. To pay offline, Android 12 and a phone that keeps the keys in its hardware; the app checks it before setting anything aside.

1. **If you have 0.5.0, 0.5.1 or one of their test versions**, it installs on top and keeps the wallet.
2. **If you have 0.4.0, uninstall it first.** Android does not install 0.6.0 on top of it, because the key that signs the app changed. Uninstalling deletes the wallet on that phone. Before you do it:
   - Finish any deposit in progress.
   - If your wallet uses a seed phrase, find the 12 words you wrote down when you created it. They are the only way to recover it, and the app does not show them again.
   - If your wallet uses a passkey, you will be able to sign in again with that same passkey.
3. Download the `.apk` file from this page on the phone and open it. Android will ask for permission to install apps from that source. From a computer: `adb install <file>.apk`.

Before uninstalling this version, check that nothing is left to collect in Charges or to take back in "Offline payments · My envelopes". Whatever is still to be collected is lost. What you set aside stays in the contract and can only go back to your wallet, but the app cannot ask for it once reinstalled. Copy the identifier it shows first: anyone can ask for it with that, [by calling the contract](protocol/pocket-envelope-v1.md#53-refund).

### Quick test

All of it is test money. With one phone:

1. Open the app. The first screen says "Testnet only, unaudited, not fit for real money."
2. Tap "Create account" and "With a seed phrase". Write down the 12 words, tap "I've saved them somewhere safe" and continue. When it asks how you will use RAÍZ, choose the payer option.
3. On the home screen, follow the three steps: "Fund with friendbot", "Activate trustline" and "Demo USDC (Blend) · relayer". You get 30 test USDC.
4. Open the map. If Android asks for your location, you can say no. Choose La Candelaria, tap a green square and "Pay here". Enter 1. With "Contribute to the territory" on, "Total to pay" is 1.02 USDC.
5. Tap "Confirm payment". The receipt shows separately what the merchant received and the contribution, and links to the transaction on Stellar Expert.

To try an offline payment you need two phones with this version. The second one only needs internet and any account.

1. On the first one, with internet, tap "Offline payments · My envelopes" on the home screen. Leave one payment of up to 26 USDC and tap "Set aside 26.52 USDC". If the app asks for fingerprint, face or PIN, authorize. It can take a minute. When it is done it says "Ready to pay offline".
2. Put that phone in airplane mode. Tap "Pay offline", choose a merchant from the list, enter 1 and tap "Sign and show the QR".
3. On the second one, tap "Scan and pay" on the home screen and point at the QR. It says "This payment is for another merchant". Tap "Collect it for…", with the name of the merchant. When the network confirms it, it says "Collected for…".
4. Turn off airplane mode on the first one and open "Offline payments · My envelopes". The payment changes to "Collected", with its transaction.

To see what a merchant sees offline, the second phone has to belong to a registered merchant who has opened the app with internet that day. In Charges, tap "Scan an offline payment". It is accepted with no connection, and collected on its own when the connection is back. Registering publishes your account as a merchant on the chain, and that cannot be erased.

### Known limits

- The full list is in [Limits of RAÍZ v2](limits.en.md). Read it before you try the app.
- You can pay with the money you set aside for about 19 hours. What you do not spend cannot be used for anything else until you take it back, about 72 hours after you set it aside. The app shows the times.
- Anyone holding your unlocked phone can pay with the money you set aside, even if your wallet uses a passkey. To have every payment ask for fingerprint, face or PIN, turn on "Biometric lock" in Profile, under Settings.
- A payer can show the same QR at two tills of one merchant that have no signal, and both would accept it. It is collected only once.
- The merchant has about a day and a half to collect an offline payment after the deadline to pay passes. The app shows the time. If it is not collected in time, it is no longer valid.
- Automatic collection depends on the phone: some close apps to save battery. To be sure, the merchant opens the app with internet before that time.
- Offline payments give no points.
- The merchants of La Candelaria are samples: they receive test USDC and nobody can move it.
- Test USDC has a daily cap for everyone. If it runs out, wait until the next day.
- "Deposit · test anchor" uses a service run by the Stellar Development Foundation, which sometimes runs out of USDC. To try payments, the 30 USDC from step 3 are enough.
- A proposal is voted on for at least three days.
