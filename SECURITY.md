# Política de seguridad

RAÍZ es software de prueba: **solo testnet, sin auditoría de seguridad y no apto para dinero real**. Aun así, queremos saber de cualquier fallo.

## Cómo reportar una vulnerabilidad

Usa el reporte privado de GitHub: pestaña **Security** de este repositorio → **Report a vulnerability**, o directamente <https://github.com/JuanWimmin/Protocolo_Raiz/security/advisories/new>.

No abras un issue público ni un PR con los detalles antes de que haya un arreglo publicado.

Incluye, si puedes:

- componente afectado (contratos, app Android o sitio) y versión o commit;
- pasos para reproducirlo, o una prueba de concepto contra testnet;
- qué permite hacer (por ejemplo: mover fondos del fondo comunitario sin votación, votar sin credencial, leer un dato que debía quedarse en el teléfono).

## Qué puedes esperar

- Acuse de recibo en un plazo de 5 días hábiles.
- Una primera evaluación en 10 días hábiles: si lo consideramos una vulnerabilidad, qué alcance tiene y qué pensamos hacer.
- Crédito en la nota de la versión que lo corrija, salvo que prefieras no aparecer.

No hay programa de recompensas.

## Alcance

Dentro del alcance:

- los contratos de `contracts/` y sus despliegues de testnet listados en `deployments.json`;
- la app Android de `android/` y el APK de la última versión publicada;
- el sitio de `landing/`, publicado en <https://raizapp.xyz>.

Fuera del alcance:

- la red de pruebas de Stellar, su RPC público, Horizon, Blend y el anchor de prueba;
- el relayer (repositorio [`raiz-relayer`](https://github.com/JuanWimmin/raiz-relayer), que tiene su propia política);
- ataques de denegación de servicio por volumen.

## Versiones con soporte

Solo la última versión etiquetada recibe correcciones de seguridad.

## Secretos

Si encuentras una clave privada, una frase semilla, un token o cualquier credencial en el repositorio, en su historia, en un APK o en un log público, repórtalo por la misma vía. No la uses.

Excepción ya conocida: la frase semilla de una wallet de prueba que aparece en dos capturas de la evidencia es pública a propósito y está dada por quemada. Ver [`docs/evidencia_sow/README.md`](docs/evidencia_sow/README.md), sección "Notas honestas".
