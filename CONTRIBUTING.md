# Cómo contribuir

Gracias por el interés. Este documento resume lo que hace falta para que un cambio entre.

## Requisitos

**Contratos (`contracts/`)**

- Rust, con la versión y los targets que fija `contracts/rust-toolchain.toml` (rustup los instala solo).
- Para compilar el Wasm de despliegue: Stellar CLI 30 o posterior y `stellar contract build`. Nunca `cargo build --target wasm32-unknown-unknown`. CI comprueba el tamaño de cada Wasm contra su presupuesto (`contracts/wasm-budget.txt`).
- Los tests de actualización usan los Wasm compilados: `contracts/scripts/test.sh` los compila y después corre `cargo test --workspace`, como CI.

```bash
cd contracts
bash scripts/test.sh
```

**App (`android/`)**

- JDK 17 y el SDK de Android.
- Para ver el mapa, el token público de Mapbox en `android/local.properties`, que no se versiona. Sin él la app compila y funciona, con el mapa en gris. Ver `docs/raiz_mapbox_setup.md`.

## Reglas

1. **Un PR por cambio**, contra `main`, que se fusiona con squash. Nadie empuja directo a `main`.
2. **Primero el test de la afirmación nueva, después el código.** La suite completa en verde antes de pedir revisión.
3. **CI es la fuente de verdad.** Lo que toque testnet con secretos corre en GitHub Actions, no en el equipo de nadie.
4. **Ningún secreto** en el repositorio, en los logs, en los fixtures ni en las capturas. Las claves de ejemplo son claves de prueba marcadas como tales.
5. **Capturas y grabaciones** se toman con las notificaciones silenciadas y se revisan a ojo antes de versionarlas. Los videos de formularios pasan por `scripts/mask_video_autofill.py`.
6. **Cero dependencias nuevas de producción** sin justificarlas por escrito en el PR.
7. **Español** en comentarios y documentación; identificadores en inglés.
8. **Lo que no se pudo comprobar, se dice** en el PR, en una sección "Lo que no se probó".

## Seguridad

Las vulnerabilidades no se reportan en issues ni en PR públicos: ver [`SECURITY.md`](SECURITY.md).

## Licencia de los aportes

El proyecto se distribuye bajo la [Licencia Apache 2.0](LICENSE). Al enviar un aporte aceptas que se publique bajo esa misma licencia, como dice su sección 5.
