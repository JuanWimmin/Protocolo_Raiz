//! RAÍZ · Vectores de los contratos.
//!
//! Este crate no tiene código. Su test `vectors` (`tests/vectors/`) despliega los contratos en
//! un entorno de prueba, los ejercita y compara lo que emiten con los JSON de esta carpeta
//! (`payment_v2.json`, `events.json`, `errors.json`), que el relayer y la app copian con su
//! SHA-256 para probar contra ellos sus decodificadores. Para regenerarlos, desde `contracts/`:
//!
//! ```text
//! UPDATE_VECTORS=1 cargo test -p raiz-vectors
//! ```

#![no_std]
