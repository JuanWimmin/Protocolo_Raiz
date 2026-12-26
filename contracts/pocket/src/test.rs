//! Tests de `pocket`. Las etiquetas `[TM-PKT-NN]` son las del mapa de tests del SOW 3: el modelo de
//! amenazas cita el test por su nombre.

// El mismo escenario que los vectores de v2: red, activo, cuentas y líneas de confianza.
#[allow(dead_code)]
#[path = "../../vectors/tests/vectors/stage.rs"]
mod stage;
mod world;

mod attacks;
mod bad_pool;
mod conservation;
mod open;
mod redeem;
mod refund;
mod ttl;
mod vectors;
