//! Los vectores de los contratos (7.2.4 del plan del SOW 2): lo que emiten de verdad, en JSON,
//! para que el relayer y la app prueben sus decodificadores contra la misma fuente.
//!
//! Cada test genera un documento en memoria ejercitando los contratos y lo compara con el
//! archivo versionado de `contracts/vectors/`. Si difieren, falla; con `UPDATE_VECTORS=1`, lo
//! reescribe. Desde `contracts/`:
//!
//! ```text
//! UPDATE_VECTORS=1 cargo test -p raiz-vectors
//! ```
//!
//! Un módulo por contrato: cada uno aporta sus errores a `errors.json` y sus ejemplos a
//! `events.json`; el del Pool, además, los pagos de `payment_v2.json`. `stage` es el escenario
//! común (red, activo, territorio y direcciones) y `json`, cómo se escribe.
//!
//! Con el mismo mecanismo, `key_classes` genera `contracts/key-classes.json`: el inventario de
//! claves de los cinco contratos (7.2.7), para la CLI de TTL del E4. Y el de `pocket`, en
//! `vectors/pocket/key-classes.json`. `keys_md` comprueba que la tabla de clases de
//! `docs/contracts/keys.md` tiene una fila por cada una de esas clases, y
//! `storage_keys` escribe `vectors/storage_keys.json`: una clave de ejemplo de cada clase, en
//! XDR, contra la que la CLI de TTL prueba su codificador.

mod governance;
mod json;
mod key_classes;
mod keys_md;
mod pool;
mod rewards;
mod stage;
mod storage_keys;
mod treasury;
mod yield_adapter;

use json::{obj, string, strings, Json};
use std::path::Path;

#[test]
fn payment_v2_json() {
    check("vectors/payment_v2.json", pool::payment_v2());
}

#[test]
fn events_json() {
    let mut events = pool::events();
    events.extend(governance::events());
    events.extend(treasury::events());
    events.extend(rewards::events());
    events.extend(yield_adapter::events());
    let (addresses, territory) = pool::events_header();
    check(
        "vectors/events.json",
        obj([
            ("schema", string("raiz-vectors/events/1")),
            (
                "notes",
                strings(&[
                    "Generado por el test `vectors` de contracts/vectors con los contratos de verdad. No se edita a mano: UPDATE_VECTORS=1 cargo test -p raiz-vectors.",
                    "Un ejemplo de cada evento de la sección 4 del plan, con la llamada que lo emite: los del Pool, los de Governance y el del Treasury, y el upgraded de los cinco. No están los que Rewards y el adaptador siguen emitiendo de v1 (redeem y claim; supply y withdrw), porque la sección 4 no los lista. Los del Pool salen de un despliegue; los de Governance y la ejecución del Treasury, de otro con el ciclo de vida de una propuesta (credenciales, propuesta, voto, recuento, ejecución y revocación). Dentro de cada uno, en el orden en que salen.",
                    "Los cinco emiten upgraded cuando el admin les cambia el código. El del Pool y el de Governance cierran sus despliegues; los del Treasury, Rewards y el adaptador van al final, cada uno de un despliegue propio.",
                    "Cada evento va como lo entrega getEvents del RPC: cada tema y los datos en XDR base64 de un ScVal. topics y data.fields son lo mismo ya decodificado; el primer tema es el nombre del evento.",
                    "Los i128 y u64 van como cadenas; las direcciones como G… o C…; los BytesN<32>, en hexadecimal; un enum sin datos (el status de proposal_tallied, un ProposalStatus), como el nombre de su variante: en XDR es un vector con ese símbolo.",
                    "El activo es el USDC de Blend en testnet, con su dirección real. Las demás direcciones salen de SHA-256(\"raiz/vectors/<rol>\") como clave pública (G…) o ID de contrato (C…): nadie tiene su clave privada. El territorio es SHA-256(\"raiz/territory/la-candelaria\") (4.6).",
                    "El wasm_hash de cada upgraded es SHA-256(\"raiz/vectors/wasm/<contrato>\"), con el nombre del contrato en el campo contract: un valor fijo, no el hash de ningún Wasm compilado.",
                ]),
            ),
            ("network_passphrase", string(stage::NETWORK_PASSPHRASE)),
            ("addresses", addresses),
            ("territory", territory),
            ("events", Json::Arr(events)),
        ]),
    );
}

#[test]
fn errors_json() {
    check(
        "vectors/errors.json",
        obj([
            ("schema", string("raiz-vectors/errors/1")),
            (
                "notes",
                strings(&[
                    "Generado por el test `vectors` de contracts/vectors. No se edita a mano: UPDATE_VECTORS=1 cargo test -p raiz-vectors.",
                    "Nombre y número de cada error de los cinco contratos, sacados de la especificación que viaja en su Wasm. En cadena, un error llega como Error(Contract, #número), y el número se lee según el contrato que lo devolvió.",
                    "Una variante nueva hace fallar el test hasta que se regenera este archivo.",
                ]),
            ),
            (
                "contracts",
                obj([
                    ("pool", pool::errors()),
                    ("governance", governance::errors()),
                    ("treasury", treasury::errors()),
                    ("rewards", rewards::errors()),
                    ("yield_adapter", yield_adapter::errors()),
                ]),
            ),
        ]),
    );
}

#[test]
fn key_classes_json() {
    check("key-classes.json", key_classes::document());
}

#[test]
fn pocket_key_classes_json() {
    check("vectors/pocket/key-classes.json", key_classes::pocket());
}

#[test]
fn storage_keys_json() {
    check("vectors/storage_keys.json", storage_keys::document());
}

#[test]
fn keys_md_has_one_row_per_class() {
    keys_md::check(&[key_classes::document(), key_classes::pocket()]);
}

/// Compara el documento generado con el archivo versionado `file` (relativo a `contracts/`), o
/// lo escribe si `UPDATE_VECTORS=1`.
fn check(file: &str, document: Json) {
    let contracts = Path::new(env!("CARGO_MANIFEST_DIR")).parent().unwrap();
    let path = contracts.join(file);
    let generated = document.render();
    if std::env::var("UPDATE_VECTORS").as_deref() == Ok("1") {
        std::fs::write(&path, &generated).unwrap();
        return;
    }
    // Sin depender del fin de línea con que el archivo esté en disco.
    let stored = std::fs::read_to_string(&path)
        .unwrap_or_default()
        .replace("\r\n", "\n");
    if stored != generated {
        let line = stored
            .lines()
            .zip(generated.lines())
            .position(|(stored, generated)| stored != generated)
            .unwrap_or_else(|| stored.lines().count().min(generated.lines().count()))
            + 1;
        panic!(
            "contracts/{file} no coincide con lo que sale de los contratos (primera diferencia \
             en la línea {line}). Si el cambio es el esperado, regenera los vectores desde \
             contracts/ con `UPDATE_VECTORS=1 cargo test -p raiz-vectors` y revisa el diff."
        );
    }
}
