# Documentación de RAÍZ

En inglés: [README.en.md](README.en.md).

RAÍZ cobra pagos a comercios en la red de pruebas de Stellar. Quien paga puede añadir un aporte del 2 % para el fondo del territorio, y los residentes que tienen una credencial deciden en qué se gasta.

**Solo testnet, sin auditoría de seguridad, no apto para dinero real.**

El proyecto son dos repositorios. En este están los contratos, la app y las herramientas. El relayer, el servicio que firma por quien opera, está en [raiz-relayer](https://github.com/JuanWimmin/raiz-relayer) y tiene su propia documentación.

## Por dónde empezar

- **Si revisas la entrega:** lee [architecture.md](architecture.md) para saber qué hay y [limits.md](limits.md) para saber qué no se afirma. Después, [EVIDENCE.md](../EVIDENCE.md) dice qué se comprueba, dónde está y con qué orden, y [threat-model.md](threat-model.md), qué se promete y qué test lo prueba.
- **Si quieres montar un territorio:** lee [limits.md](limits.md) y [data-inventory.md](data-inventory.md), que dice qué queda público, antes de decidir. Después sigue [onboarding-territorio.md](onboarding-territorio.md). Para desplegar tus propios contratos y tu relayer, [deployment.md](deployment.md).
- **Si operas un despliegue:** [contracts/roles.md](contracts/roles.md) tiene los procedimientos del admin; [ttl.md](ttl.md), cómo mantener vivos los contratos; y el [manual del relayer](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md), lo demás.
- **Si quieres cobrar pagos sin señal por tu cuenta:** [gateway.md](gateway.md) dice cómo correr una pasarela propia y revisar los teléfonos, sin depender del servidor de RAÍZ.
- **Si vas a cambiar el código:** empieza por [CONTRIBUTING.md](../CONTRIBUTING.md) y [architecture.md](architecture.md). Para los contratos, [contracts/README.md](contracts/README.md). Para compilar la app, [el README](../README.md#3-app-android).

## Lo vigente

Estos documentos describen la versión 2.

| Documento | Qué es |
|---|---|
| [architecture.md](architecture.md) | Las piezas, quién firma qué, dónde queda cada dato y los flujos principales |
| [limits.md](limits.md) y [limits.en.md](limits.en.md) | Lo que RAÍZ no hace, no garantiza o no protege, en español y en inglés |
| [threat-model.md](threat-model.md) | Quién puede atacar y hasta dónde llega, el pago sin señal amenaza por amenaza, cada promesa con el test que la prueba, y las que no tienen test |
| [data-inventory.md](data-inventory.md) | Qué datos hay en la cadena, en el relayer, en el teléfono y en otros servicios, cuánto duran y cómo se borran |
| [contracts/README.md](contracts/README.md) | Los contratos: qué hace cada uno, cómo se llaman entre sí y cómo se compilan |
| [contracts/reference.md](contracts/reference.md) | Cada función, evento y error de los contratos |
| [contracts/keys.md](contracts/keys.md) | Qué guarda cada contrato y cuánto vive |
| [contracts/roles.md](contracts/roles.md) | Qué pueden el admin y el operador, cómo se cambia al operador y cómo se actualiza un contrato |
| [contracts/limits.md](contracts/limits.md) | Los límites de los contratos, con su valor y su test |
| [protocol/pocket-envelope-v1.md](protocol/pocket-envelope-v1.md) | La especificación del pago diferido: qué se firma, qué hace el contrato `pocket` y qué comprueba el comercio sin señal |
| [relayer-api.md](relayer-api.md) | Las rutas del relayer, con sus errores y sus cupos. Es una copia, fijada a un commit de su repositorio |
| [gateway.md](gateway.md) | Cómo cobrar un pago sin señal desde una terminal, correr una pasarela propia y saber el nivel de un teléfono |
| [onboarding-territorio.md](onboarding-territorio.md) | Los pasos para poner un territorio, con sus comercios y sus residentes |
| [consent/README.md](consent/README.md) | El consentimiento que acepta un comercio y cómo se publica una versión nueva |
| [metric.md](metric.md) | Qué proporción de los pagos lleva aporte, cómo se mide y cómo se vuelve a calcular |
| [sep10-sep24-limits.md](sep10-sep24-limits.md) | El depósito con el anchor de prueba: qué hace la app, qué no y qué faltaría para producción |
| [ttl.md](ttl.md) | Cómo se mantienen vivos los contratos, quién lo paga y cuánto cuesta |
| [deployment.md](deployment.md) | Del commit al despliegue de los contratos, el relayer y la app, y cómo comprobarlo |
| [release.md](release.md) | Cómo se firma un tag y cómo se publica un Release |
| [checklist-rc.md](checklist-rc.md) | El recorrido completo de la app en un teléfono, paso a paso, con la transacción de cada uno |
| [checklist-offline.md](checklist-offline.md) | El pago sin señal con dos teléfonos en modo avión, paso a paso |
| [notas-0.5.0.md](notas-0.5.0.md) | Las notas de la app 0.5.0, en español y en inglés: qué trae, cómo se instala y una prueba rápida |
| [notas-0.5.1.md](notas-0.5.1.md) | Las notas de la app 0.5.1, que corrige la ubicación en el registro de comercios, en español y en inglés |
| [notas-0.6.0.md](notas-0.6.0.md) | Las notas de la app 0.6.0, que paga sin señal, en español y en inglés |
| [raiz_mapbox_setup.md](raiz_mapbox_setup.md) | Cómo conseguir el token de Mapbox que hace falta para ver el mapa de la app |

Cada herramienta tiene su documento junto al código o en esta carpeta:

| Herramienta | Qué hace | Documento |
|---|---|---|
| `tools/evidence` | Despliega los contratos y comprueba la evidencia del despliegue | [tools/evidence/README.md](../tools/evidence/README.md) |
| `tools/ttl` | Alarga la vida de lo que guardan los contratos | [tools/ttl/README.md](../tools/ttl/README.md) |
| `tools/acceptance` | Hace el índice de evidencia y lo comprueba | [tools/acceptance/README.md](../tools/acceptance/README.md) |
| `tools/seed` | Da de alta un territorio con sus comercios | [onboarding-territorio.md](onboarding-territorio.md) |
| `tools/metric` | Calcula la métrica del aporte desde la cadena | [metric.md](metric.md) |
| `tools/pocket-vectors` | Genera los vectores de prueba del pago diferido y los comprueba. También lee un pago y comprueba sus firmas | [protocol/pocket-envelope-v1.md](protocol/pocket-envelope-v1.md#11-vectores) |

Los enlaces, los comandos y los tests que citan estos documentos se comprueban en cada pull request, con [`scripts/check_docs.py`](../scripts/check_docs.py).

## Lo histórico

Se conserva como registro. Describe la versión 1 o planes anteriores, **no se actualiza y no sirve para entender la versión 2**.

| Documento | Qué es |
|---|---|
| [ARQUITECTURA_TECNICA.md](ARQUITECTURA_TECNICA.md) | La arquitectura de la versión 1 |
| [raiz_v2_spec_contratos.md](raiz_v2_spec_contratos.md) y [RaizModels.kt](RaizModels.kt) | La especificación de los contratos de la versión 1 y sus modelos en Kotlin. El "v2" del nombre es anterior a la versión 2 de hoy |
| [evidencia_sow/](evidencia_sow/README.md) | La evidencia del primer SOW, con sus capturas y sus videos |
| [PLAN_CLAUDE_CODE_SOW.md](PLAN_CLAUDE_CODE_SOW.md) | El plan de trabajo del primer SOW |
| [ESTADO_PROYECTO_2026-07-31.md](ESTADO_PROYECTO_2026-07-31.md) y [REVISION_2026-08-27.md](REVISION_2026-08-27.md) | Dos revisiones de la versión 1 |
| [NuevaPropuesta/](NuevaPropuesta) | Propuestas de julio y agosto de 2026 para lo que vendría después |
| [raiz_prompt_claude_code.md](raiz_prompt_claude_code.md) | El encargo con el que empezó el proyecto, en un hackathon |
| [pre_vistas/](pre_vistas) y [passport_design_reference.png](passport_design_reference.png) | Bocetos de las pantallas |
| [presentacion/](presentacion) | Presentaciones del proyecto |

## Si un documento cita "el plan"

Los números como 9.4 o D-24 son del plan de trabajo del SOW 2, que no está en el repositorio. No hace falta para entender estos documentos.
