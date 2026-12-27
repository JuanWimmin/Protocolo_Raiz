//! El escenario de los tests: la red de testnet, el Pool y Rewards de v2 de verdad, y `pocket` en
//! la dirección de los vectores, para que las firmas de `envelope-v1.json` valgan aquí.

use super::stage;
use crate::{Error, PocketContract, PocketContractClient};
use pool::PoolContract;
use raiz_common::testutils::testnet_ttl;
use serde_json::Value;
use soroban_sdk::{
    testutils::{Ledger as _, MockAuth, MockAuthInvoke},
    token, Address, BytesN, Env, IntoVal, InvokeError, Vec,
};

/// El ledger en el que se abre el bolsillo de los vectores.
pub const NOW: u32 = 5_000_000;
/// Lo que da la app para pagar y para cobrar: 24 y 48 horas.
pub const PAY_WINDOW: u32 = 17_280;
pub const REDEEM_WINDOW: u32 = 34_560;
/// Con lo que empieza quien paga: 1 000 USDC.
pub const PAYER_FUNDS: i128 = 10_000_000_000;

/// Por qué falló una llamada: con un error de `pocket`, con el de otro contrato
/// (`InvokeError::Contract`) o porque la abortó la red (`InvokeError::Abort`).
pub type Failure = Result<Error, InvokeError>;

/// La red abortó la llamada: falta una autorización o no vale una firma.
pub const ABORTED: Failure = Err(InvokeError::Abort);

/// El contrato del activo rechaza una transferencia sin saldo.
pub const NO_BALANCE: Failure = Err(InvokeError::Contract(10));

/// Los argumentos de `open`. Cada test cambia los que le interesan.
#[derive(Clone)]
pub struct Open {
    pub payer: Address,
    pub pocket_id: BytesN<32>,
    pub public_keys: Vec<BytesN<65>>,
    pub cap: i128,
    pub valid_until: u32,
    pub redeem_until: u32,
    pub attestation_hash: BytesN<32>,
}

pub struct World {
    pub env: Env,
    pub fixture: Value,
    pub admin: Address,
    pub pocket: Address,
    pub pool: Address,
    pub usdc: Address,
    /// Es un contrato, como la wallet passkey de la app: `mock_auths` no admite cuentas.
    pub payer: Address,
}

impl World {
    pub fn new() -> World {
        let env = stage::env();
        testnet_ttl(&env);
        env.ledger().set_sequence_number(NOW);
        let fixture: Value =
            serde_json::from_str(include_str!("../../../vectors/pocket/envelope-v1.json")).unwrap();

        let (usdc, _) = stage::usdc(&env);
        let admin = stage::account(&env, "admin");
        let operator = stage::account(&env, "operator");
        let pool = stage::contract(&env, "pool");
        let rewards = stage::contract(&env, "rewards");
        env.register_at(
            &pool,
            PoolContract,
            (
                &admin,
                &operator,
                &usdc,
                &stage::contract(&env, "treasury"),
                &rewards,
                &stage::contract(&env, "yield_adapter"),
            ),
        );
        let pocket = Address::from_str(&env, fixture["pocket"]["contract"].as_str().unwrap());
        env.register_at(&pocket, PocketContract, (&admin, &pool));

        let payer = stage::contract(&env, "payer");
        token::StellarAssetClient::new(&env, &usdc).mint(&payer, &PAYER_FUNDS);

        // Desde aquí, nadie firma nada que el test no pida.
        env.mock_auths(&[]);
        World {
            env,
            fixture,
            admin,
            pocket,
            pool,
            usdc,
            payer,
        }
    }

    pub fn client(&self) -> PocketContractClient<'_> {
        PocketContractClient::new(&self.env, &self.pocket)
    }

    pub fn balance(&self, address: &Address) -> i128 {
        token::Client::new(&self.env, &self.usdc).balance(address)
    }

    /// Unos bytes de los vectores, en su tamaño.
    pub fn bytes<const N: usize>(&self, hex: &Value) -> BytesN<N> {
        BytesN::from_array(&self.env, &decode(hex).try_into().unwrap())
    }

    /// Las primeras `count` llaves públicas de los vectores.
    pub fn keys(&self, count: usize) -> Vec<BytesN<65>> {
        let keys = self.fixture["pocket"]["publicKeys"].as_array().unwrap();
        Vec::from_iter(&self.env, keys[..count].iter().map(|key| self.bytes(key)))
    }

    /// El bolsillo de los vectores, con cinco llaves.
    pub fn args(&self) -> Open {
        let pocket = &self.fixture["pocket"];
        Open {
            payer: self.payer.clone(),
            pocket_id: self.bytes(&pocket["pocketId"]),
            public_keys: self.keys(5),
            cap: pocket["cap"].as_str().unwrap().parse().unwrap(),
            valid_until: NOW + PAY_WINDOW,
            redeem_until: NOW + PAY_WINDOW + REDEEM_WINDOW,
            attestation_hash: self.bytes(&self.fixture["attestation"]["bundle"]["sha256"]),
        }
    }

    /// Deja como única firma disponible la de `payer` para esa apertura: la llamada y, dentro, la
    /// transferencia de `locked` a `pocket`. Nada más.
    pub fn sign_open(&self, open: &Open, locked: i128) {
        self.env.mock_auths(&[MockAuth {
            address: &open.payer,
            invoke: &MockAuthInvoke {
                contract: &self.pocket,
                fn_name: "open",
                args: (
                    &open.payer,
                    &open.pocket_id,
                    &open.public_keys,
                    open.cap,
                    open.valid_until,
                    open.redeem_until,
                    &open.attestation_hash,
                )
                    .into_val(&self.env),
                sub_invokes: &[MockAuthInvoke {
                    contract: &self.usdc,
                    fn_name: "transfer",
                    args: (&open.payer, &self.pocket, locked).into_val(&self.env),
                    sub_invokes: &[],
                }],
            },
        }]);
    }

    /// `open` con las firmas que haya.
    pub fn call_open(&self, open: &Open) -> Result<i128, Failure> {
        let result = self.client().try_open(
            &open.payer,
            &open.pocket_id,
            &open.public_keys,
            &open.cap,
            &open.valid_until,
            &open.redeem_until,
            &open.attestation_hash,
        );
        result.map(|locked| locked.unwrap())
    }

    /// Firma lo que se va a bloquear, abre y retira la firma.
    pub fn open(&self, open: &Open) -> Result<i128, Failure> {
        // Un tope que desborda falla antes de transferir: da igual qué monto se firme.
        let contribution = open.cap.checked_mul(200).unwrap_or(0) / 10_000;
        let each = open.cap.saturating_add(contribution);
        self.sign_open(open, each.saturating_mul(open.public_keys.len().into()));
        let result = self.call_open(open);
        self.env.mock_auths(&[]);
        result
    }
}

pub fn decode(hex: &Value) -> std::vec::Vec<u8> {
    let hex = hex.as_str().unwrap();
    (0..hex.len())
        .step_by(2)
        .map(|at| u8::from_str_radix(&hex[at..at + 2], 16).unwrap())
        .collect()
}
