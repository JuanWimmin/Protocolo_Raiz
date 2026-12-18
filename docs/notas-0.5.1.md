# Notas de RAÍZ 0.5.1

*English version [below](#in-english).*

## Qué cambia desde la 0.5.0

El registro de comercios ya no acepta la ubicación con la que abre el mapa. En ese paso, el mapa abre en Cartagena, y hasta ahora un toque sin moverlo fijaba ahí el negocio. Así quedó en Cartagena un comercio de La Candelaria, que está en Bogotá. Ahora ese toque no fija nada: la app pide mover el mapa hasta el negocio o buscar su dirección.

Lo demás no cambia. Se instala encima de la 0.5.0, de su candidata o de la beta, y conserva la wallet.

## Qué trae la 0.5

La 0.5 es la primera versión de la app para los contratos v2 de RAÍZ, desplegados en testnet como `v0.5.0-alpha.1`. Son contratos nuevos y empiezan de cero: los comercios, los puntos y las propuestas de la 0.4.0 no pasan a esta versión.

- **El aporte lo decide quien paga.** El 2 % para el fondo del territorio viene activado y se puede quitar. El total se ve antes de confirmar. El recibo sale de lo que registró la red, no de lo que calculó el teléfono.
- **Residencia por invitación.** Quien opera el territorio reparte códigos de un solo uso. Al canjear uno se recibe la credencial que permite proponer y votar.
- **Alta de comercio con consentimiento.** Antes de registrarse, la app enseña qué va a ser público. En la cadena queda una ubicación aproximada, un cuadro de unos 110 metros, y no la dirección.
- **El fondo, a la vista.** Cualquiera puede ver lo recaudado, las propuestas y los gastos. También puede cerrar una votación que ya terminó y ejecutar lo que se aprobó.
- **Menos datos en el teléfono y fuera de él.** El historial de pagos solo se guarda en el teléfono y se borra al cerrar la sesión. La frase semilla no sale en las capturas de pantalla.
- **Volver a entrar con tu passkey**, también en un teléfono nuevo o tras reinstalar la app. En la 0.4.0 fallaba.
- **En español y en inglés**, según el idioma del teléfono.
- **Ya no hay modo demo.**

## Lista de punta a punta

[La lista](https://github.com/JuanWimmin/Protocolo_Raiz/blob/main/docs/checklist-rc.md) recorre la app entera en un teléfono, desde instalarla hasta que el fondo del territorio paga una propuesta. Los resultados se anotan ahí, con la transacción de cada paso.

## Cómo se instala

Hace falta Android 8.0 o posterior. Para crear una wallet con passkey, Android 9 o posterior.

1. **Si tienes la 0.4.0, desinstálala primero.** Android no instala la 0.5.1 encima, porque cambió la llave que firma la app. Al desinstalarla se borra la wallet de ese teléfono. Antes:
   - Termina cualquier depósito que esté en curso.
   - Si tu wallet es de frase semilla, busca las 12 palabras que apuntaste al crearla. Son la única forma de recuperarla, y la app no las vuelve a enseñar.
   - Si tu wallet es de passkey, podrás volver a entrar con esa misma passkey.
2. Descarga en el teléfono el archivo `.apk` de esta página y ábrelo. Android te pedirá permiso para instalar apps de esa fuente. Desde un computador: `adb install <archivo>.apk`.

Las versiones siguientes se instalan encima de esta sin perder la wallet.

## Prueba rápida

Todo es dinero de prueba.

1. Abre la app. La primera pantalla dice "Solo testnet, sin auditoría, no apta para dinero real."
2. Toca "Crear cuenta" y "Con frase semilla". Apunta las 12 palabras, toca "Ya las guardé en un lugar seguro" y sigue. Cuando pregunte cómo usarás RAÍZ, elige "Soy pagador".
3. En Inicio, sigue los tres pasos: "Fondear con friendbot", "Activar trustline" y "USDC demo (Blend) · relayer". Llegan 20 USDC de prueba.
4. Abre el mapa. Si Android pide tu ubicación, puedes decir que no. Elige La Candelaria (si el mapa abre lejos y no ves cuadros, acércalo hasta Bogotá; el porqué está en los límites conocidos), toca un cuadro verde y "Pagar aquí". Escribe 1. Con "Aportar al territorio" encendido, "Total a pagar" es 1,02 USDC.
5. Toca "Confirmar pago". El recibo separa lo que recibió el comercio y el aporte, y enlaza la transacción en Stellar Expert.

Para ver el cambio de esta versión:

1. En Perfil, abre Configuración y toca "Registrarme como comerciante". Acepta el consentimiento, elige un territorio y sigue hasta la ubicación.
2. Toca el mapa sin moverlo. No se fija nada, y la app dice "El mapa abre en Cartagena. Muévelo hasta tu negocio antes de tocarlo, o busca su dirección."
3. Mueve el mapa y tócalo, o busca una dirección: ahora sí se fija el cuadro. No hace falta terminar el registro, que publica tu cuenta como comercio en la cadena, y eso no se borra.

## Límites conocidos

- La lista completa está en [Límites de RAÍZ v2](limits.md). Conviene leerla antes de probar la app.
- Los comercios de La Candelaria son de muestra: cobran USDC de prueba y nadie puede moverlo.
- El USDC de prueba tiene un tope diario para todos. Si se agota, hay que esperar al día siguiente.
- "Depositar · anchor de prueba" usa un servicio de la Stellar Development Foundation, que a veces se queda sin USDC. Para probar los pagos bastan los 20 USDC del paso 3.
- Una propuesta se vota durante tres días como mínimo.
- El registro solo rechaza el toque con el mapa tal como abre. Si lo mueves o lo acercas un poco y tocas en Cartagena, lo acepta.
- El comercio de La Candelaria que quedó en Cartagena sigue registrado hasta que lo dé de baja quien opera el territorio o el propio comercio. Mientras siga, al elegir La Candelaria el mapa se abre lejos, con Cartagena y Bogotá a la vista: acércalo hasta Bogotá para ver los cuadros.

---

## In English

### What changed since 0.5.0

Merchant registration no longer accepts the location the map opens at. In that step, the map opens in Cartagena, and until now a tap without moving it set the business there. That is how a merchant of La Candelaria, which is in Bogotá, ended up in Cartagena. Now that tap sets nothing: the app asks you to move the map to the business or to search for its address.

Nothing else changes. It installs on top of 0.5.0, its candidate or the beta, and keeps the wallet.

### What 0.5 brings

0.5 is the first version of the app for the v2 contracts of RAÍZ, deployed on testnet as `v0.5.0-alpha.1`. They are new contracts and start from zero: the merchants, points and proposals of 0.4.0 do not carry over.

- **Payers decide on the contribution.** The 2 % for the territory's fund is on by default and can be turned off. The total is shown before you confirm. The receipt comes from what the network recorded, not from what the phone calculated.
- **Residency by invitation.** Whoever operates the territory hands out single-use codes. Redeeming one gives you the credential that lets you propose and vote.
- **Merchant registration with consent.** Before you register, the app shows what will be public. The chain keeps an approximate location, a square of about 110 meters, and not the address.
- **The fund in plain sight.** Anyone can see what was collected, the proposals and the spending. Anyone can also close a vote that has ended and carry out what was approved.
- **Less data, on the phone and off it.** The payment history is kept only on the phone and is deleted when you sign out. The seed phrase does not appear in screenshots.
- **Signing in again with your passkey**, also on a new phone or after reinstalling the app. It failed in 0.4.0.
- **In Spanish and English**, following the language of the phone.
- **The demo mode is gone.**

### End-to-end checklist

[The checklist](https://github.com/JuanWimmin/Protocolo_Raiz/blob/main/docs/checklist-rc.md) (in Spanish) walks through the whole app on a phone, from installing it to the territory's fund paying for a proposal. The results are recorded there, with the transaction of each step.

### How to install it

You need Android 8.0 or later. To create a wallet with a passkey, Android 9 or later.

1. **If you have 0.4.0, uninstall it first.** Android does not install 0.5.1 on top of it, because the key that signs the app changed. Uninstalling deletes the wallet on that phone. Before you do it:
   - Finish any deposit in progress.
   - If your wallet uses a seed phrase, find the 12 words you wrote down when you created it. They are the only way to recover it, and the app does not show them again.
   - If your wallet uses a passkey, you will be able to sign in again with that same passkey.
2. Download the `.apk` file from this page on the phone and open it. Android will ask for permission to install apps from that source. From a computer: `adb install <file>.apk`.

Later versions install on top of this one and keep the wallet.

### Quick test

All of it is test money.

1. Open the app. The first screen says "Testnet only, unaudited, not fit for real money."
2. Tap "Create account" and "With a seed phrase". Write down the 12 words, tap "I've saved them somewhere safe" and continue. When it asks how you will use RAÍZ, choose the payer option.
3. On the home screen, follow the three steps: "Fund with friendbot", "Activate trustline" and "Demo USDC (Blend) · relayer". You get 20 test USDC.
4. Open the map. If Android asks for your location, you can say no. Choose La Candelaria (if the map opens far out and you see no squares, zoom in on Bogotá; the known limits explain why), tap a green square and "Pay here". Enter 1. With "Contribute to the territory" on, "Total to pay" is 1.02 USDC.
5. Tap "Confirm payment". The receipt shows separately what the merchant received and the contribution, and links to the transaction on Stellar Expert.

To see the change in this version:

1. In Profile, open Settings and tap "Register as a merchant". Accept the consent, choose a territory and continue to the location.
2. Tap the map without moving it. Nothing is set, and the app says "The map opens in Cartagena. Move it to your business before tapping, or search for its address."
3. Move the map and tap it, or search for an address: now the square is set. You do not need to finish the registration, which publishes your account as a merchant on the chain, and that cannot be erased.

### Known limits

- The full list is in [Limits of RAÍZ v2](limits.en.md). Read it before you try the app.
- The merchants of La Candelaria are samples: they receive test USDC and nobody can move it.
- Test USDC has a daily cap for everyone. If it runs out, wait until the next day.
- "Deposit · test anchor" uses a service run by the Stellar Development Foundation, which sometimes runs out of USDC. To try payments, the 20 USDC from step 3 are enough.
- A proposal is voted on for at least three days.
- Registration only rejects the tap with the map as it opens. If you move or zoom it a little and tap in Cartagena, it accepts it.
- The La Candelaria merchant that ended up in Cartagena stays registered until whoever operates the territory, or the merchant itself, removes it. Until then, choosing La Candelaria opens the map far out, with Cartagena and Bogotá in view: zoom in on Bogotá to see the squares.
