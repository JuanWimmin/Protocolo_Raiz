//! RAÍZ · Tests de actualización de los cinco contratos de v2 (CT-UPG, sección 7.2.6 del plan del
//! SOW 2) y de `pocket`, el del pago diferido.
//!
//! Este crate no tiene código. Su test `upgrade` (`tests/upgrade/`) hace lo siguiente con cada
//! contrato:
//! - lo registra desde su Wasm compilado y le escribe estado;
//! - lo actualiza al mismo contrato compilado con la feature `upgrade-fixture`;
//! - comprueba que el estado sigue, que `version()` cambia y que solo el admin puede.
//!
//! Desde `contracts/`, `bash scripts/test.sh` compila los dos juegos de Wasm y corre todos los
//! tests del workspace.

#![no_std]
