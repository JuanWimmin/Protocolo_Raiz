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

use crate::Error;

/// La app y la pasarela leen el número, no el nombre: los de la especificación (5.5) no cambian.
#[test]
fn error_numbers_are_in_the_600_series() {
    let numbers = [
        (Error::PocketNotFound, 601),
        (Error::PocketExists, 602),
        (Error::InvalidKeyCount, 603),
        (Error::InvalidAmount, 604),
        (Error::InvalidWindow, 605),
        (Error::BeyondMaxTtl, 606),
        (Error::KeyNotFound, 607),
        (Error::KeyUsed, 608),
        (Error::AmountOverCap, 609),
        (Error::RedeemExpired, 610),
        (Error::RefundTooEarly, 611),
        (Error::AlreadyRefunded, 612),
        (Error::PaymentMismatch, 613),
    ];
    for (error, number) in numbers {
        assert_eq!(error as u32, number, "{error:?}");
    }
    for number in 0..1_000 {
        let known = Error::try_from(soroban_sdk::Error::from_contract_error(number)).is_ok();
        assert_eq!(known, (601..=613).contains(&number), "{number}");
    }
}
