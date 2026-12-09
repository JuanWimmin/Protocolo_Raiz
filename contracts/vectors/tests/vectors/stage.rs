//! Lo común a los vectores de todos los contratos: la red de testnet, el USDC de Blend con su
//! dirección real, el territorio de 4.6 y direcciones deterministas.
//!
//! Las direcciones de los roles salen de `SHA-256("raiz/vectors/<rol>")`, usado como clave
//! pública de una cuenta (`G…`) o como ID de un contrato (`C…`): nadie tiene una clave privada
//! que las controle, y en los tests ninguna firma se comprueba.

use soroban_sdk::{
    testutils::{ContractFunctionSet, EnvTestConfig, Ledger as _},
    xdr::{self, Limits, WriteXdr},
    Address, Bytes, BytesN, Env, TryFromVal,
};
use std::rc::Rc;

pub const NETWORK_PASSPHRASE: &str = "Test SDF Network ; September 2015";
// El activo del fondo es el USDC de Blend en testnet (ver el CLAUDE.md de la raíz).
pub const USDC_ISSUER: &str = "GATALTGTWIOT6BUDBCZM3Q4OQ4BO2COLOAZ7IYSKPLC2PMSOPPGF5V56";
pub const USDC_CONTRACT: &str = "CAQCFVLOBK5GIULPNZRGATJJMIZL5BSP7X5YJVMGCPTUEPFM4AVSRCJU";
pub const TERRITORY_SLUG: &str = "la-candelaria";
pub const TERRITORY_NAME: &str = "La Candelaria";

/// Un entorno con el identificador de red de testnet y todas las autorizaciones simuladas.
pub fn env() -> Env {
    // Sin guardar la foto del entorno al terminar: los vectores no la usan.
    let env = Env::new_with_config(EnvTestConfig {
        capture_snapshot_at_drop: false,
    });
    env.ledger()
        .set_network_id(sha256(&env, NETWORK_PASSPHRASE).to_array());
    env.mock_all_auths();
    env
}

/// Despliega el contrato del USDC de Blend, con su emisor en el ledger. Devuelve su dirección y
/// el activo.
pub fn usdc(env: &Env) -> (Address, xdr::Asset) {
    let issuer = Address::from_str(env, USDC_ISSUER);
    open_account(env, &issuer);
    let asset = xdr::Asset::CreditAlphanum4(xdr::AlphaNum4 {
        asset_code: xdr::AssetCode4(*b"USDC"),
        issuer: account_id(&issuer),
    });
    let serialized = Bytes::from_slice(env, &asset.to_xdr(Limits::none()).unwrap());
    let address = env.deployer().with_stellar_asset(serialized).deploy();
    // Con la red y el activo de testnet, el contrato sale con la dirección que tiene allí.
    assert_eq!(address, Address::from_str(env, USDC_CONTRACT));
    (address, asset)
}

pub fn sha256(env: &Env, text: &str) -> BytesN<32> {
    env.crypto()
        .sha256(&Bytes::from_slice(env, text.as_bytes()))
        .to_bytes()
}

/// Sube `contract` como si fuera un Wasm, con el hash `SHA-256("raiz/vectors/wasm/<name>")`: el
/// código al que se actualiza el contrato `name` en los vectores. Es el mismo contrato, así que
/// actualizar no cambia nada salvo el hash, que es lo que lleva `upgraded`.
pub fn upload<C: ContractFunctionSet + 'static>(env: &Env, name: &str, contract: C) -> BytesN<32> {
    env.upload_at(sha256(env, &format!("raiz/vectors/wasm/{name}")), contract)
}

/// El territorio de los vectores: `SHA-256("raiz/territory/la-candelaria")` (4.6).
pub fn territory(env: &Env) -> BytesN<32> {
    sha256(env, &format!("raiz/territory/{TERRITORY_SLUG}"))
}

fn role(env: &Env, role: &str) -> [u8; 32] {
    sha256(env, &format!("raiz/vectors/{role}")).to_array()
}

/// La cuenta (`G…`) de un rol.
pub fn account(env: &Env, name: &str) -> Address {
    let key = xdr::PublicKey::PublicKeyTypeEd25519(xdr::Uint256(role(env, name)));
    Address::try_from_val(env, &xdr::ScAddress::Account(xdr::AccountId(key))).unwrap()
}

/// El contrato (`C…`) de un rol.
pub fn contract(env: &Env, name: &str) -> Address {
    let id = xdr::ContractId(xdr::Hash(role(env, name)));
    Address::try_from_val(env, &xdr::ScAddress::Contract(id)).unwrap()
}

fn account_id(address: &Address) -> xdr::AccountId {
    match xdr::ScAddress::try_from(address).unwrap() {
        xdr::ScAddress::Account(id) => id,
        other => panic!("no es una cuenta: {other:?}"),
    }
}

/// Abre la cuenta en el ledger, sin saldo. El contrato del activo necesita al emisor, y una
/// cuenta `G…` necesita existir para tener línea de confianza.
pub fn open_account(env: &Env, address: &Address) {
    let account_id = account_id(address);
    add_entry(
        env,
        xdr::LedgerKey::Account(xdr::LedgerKeyAccount {
            account_id: account_id.clone(),
        }),
        xdr::LedgerEntryData::Account(xdr::AccountEntry {
            account_id,
            balance: 0,
            seq_num: xdr::SequenceNumber(0),
            num_sub_entries: 0,
            inflation_dest: None,
            flags: 0,
            home_domain: Default::default(),
            thresholds: xdr::Thresholds([1; 4]),
            signers: Default::default(),
            ext: xdr::AccountEntryExt::V0,
        }),
    );
}

/// Le da a la cuenta una línea de confianza autorizada con el activo: sin ella, una cuenta
/// `G…` no puede recibirlo.
pub fn open_trustline(env: &Env, address: &Address, asset: &xdr::Asset) {
    let account_id = account_id(address);
    let xdr::Asset::CreditAlphanum4(code) = asset.clone() else {
        panic!("el activo de los vectores es de cuatro letras");
    };
    let asset = xdr::TrustLineAsset::CreditAlphanum4(code);
    add_entry(
        env,
        xdr::LedgerKey::Trustline(xdr::LedgerKeyTrustLine {
            account_id: account_id.clone(),
            asset: asset.clone(),
        }),
        xdr::LedgerEntryData::Trustline(xdr::TrustLineEntry {
            account_id,
            asset,
            balance: 0,
            limit: i64::MAX,
            flags: xdr::TrustLineFlags::AuthorizedFlag as u32,
            ext: xdr::TrustLineEntryExt::V0,
        }),
    );
}

// El SDK no tiene una función pública para crear cuentas ni líneas de confianza: se escriben en
// el ledger del entorno como lo hace el propio SDK al registrar un activo.
fn add_entry(env: &Env, key: xdr::LedgerKey, data: xdr::LedgerEntryData) {
    let entry = xdr::LedgerEntry {
        last_modified_ledger_seq: 0,
        data,
        ext: xdr::LedgerEntryExt::V0,
    };
    env.host()
        .add_ledger_entry(&Rc::new(key), &Rc::new(entry), None)
        .unwrap();
}
