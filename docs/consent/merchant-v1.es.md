# Consentimiento para registrar un comercio en RAÍZ

Versión 1. Lee este texto antes de registrarte como comercio. Si lo aceptas, la app envía los datos del registro al servidor del operador de RAÍZ, que registra el comercio en la cadena de bloques de Stellar.

## Lo que queda público para siempre

El registro queda escrito en la cadena. Cualquiera puede leer estos datos, ahora y en el futuro:

- La dirección de tu wallet, la que recibe los pagos.
- El territorio en el que te registras.
- La categoría de tu comercio.
- La celda de tu ubicación: un cuadrado de una milésima de grado de lado, unos 111 m de norte a sur y como mucho 111 m de este a oeste. El teléfono redondea la posición que eliges antes de enviarla: ni el servidor del operador ni la cadena reciben el punto exacto.
- El nombre del comercio, si lo das. Es opcional: si dejas el campo vacío, no se envía. No pongas datos personales en él.
- Un código (hash) que identifica la versión de este texto que aceptaste.
- La fecha y la hora del registro.

Ni tú ni el operador pueden borrar estos datos del historial de la cadena, y cualquiera puede copiarlos. Los pagos que recibas también son públicos: tu dirección, el territorio, el precio y el aporte de cada pago.

## Quién afirma tu consentimiento

El registro lo envía y lo firma el operador de RAÍZ, no tu wallet. Al registrarte, el operador afirma que aceptaste este texto. Ninguna firma tuya lo prueba.

## Cómo darte de baja

Retirar tu consentimiento es darte de baja como comercio. Puedes hacerlo tú solo, firmando con tu wallet una llamada a la función deregister_merchant del contrato, o puede hacerlo el operador. Después de la baja, ya no apareces en la lista del territorio y no puedes recibir pagos por RAÍZ. La baja también queda pública en la cadena.

La baja no borra lo ya publicado: el registro, sus datos y los pagos siguen en el historial de la cadena, y las copias que otros hayan hecho no desaparecen.

## Fuera de la cadena

Para registrarte, la app envía estos datos al servidor del operador, que también ve la dirección IP de tu conexión. Si buscas tu dirección en el mapa, el texto que escribes va a Mapbox, el proveedor del mapa. El mapa también se carga desde Mapbox, que así ve qué zona miras.
