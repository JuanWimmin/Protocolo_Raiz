//! El escenario de los tests: la red de testnet, el Pool y Rewards de v2 de verdad, y `pocket` en
//! la dirección de los vectores, para que las firmas de `envelope-v1.json` valgan aquí.

use super::stage;
use crate::{envelope_message, Error, KeyState, PocketContract, PocketContractClient};
use p256::ecdsa::{signature::Signer as _, Signature, SigningKey};
use pool::{PoolContract, PoolContractClient};
use raiz_common::testutils::testnet_ttl;
use rewards::RewardsContract;
use serde_json::Value;
use soroban_sdk::{
    testutils::{Ledger as _, MockAuth, MockAuthInvoke},
    token,
    xdr::Asset,
    Address, Bytes, BytesN, Env, IntoVal, InvokeError, String, Symbol, Vec,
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

/// Los argumentos de `redeem`.
#[derive(Clone)]
pub struct Envelope {
    pub pocket_id: BytesN<32>,
    pub key_index: u32,
    pub merchant: Address,
    pub amount: i128,
    pub contribute: bool,
    pub signature: BytesN<64>,
}

#[derive(Clone)]
pub struct World {
    pub env: Env,
    pub fixture: Value,
    pub admin: Address,
    pub pocket: Address,
    pub pool: Address,
    pub rewards: Address,
    pub usdc: Address,
    asset: Asset,
    pub territory: BytesN<32>,
    /// Es un contrato, como la wallet passkey de la app: `mock_auths` no admite cuentas.
    pub payer: Address,
    /// Los dos comercios de los vectores, una cuenta y un contrato. El Pool los tiene verificados.
    pub account_merchant: Address,
    pub contract_merchant: Address,
}

impl World {
    pub fn new() -> World {
        let env = stage::env();
        testnet_ttl(&env);
        env.ledger().set_sequence_number(NOW);
        let fixture: Value =
            serde_json::from_str(include_str!("../../../vectors/pocket/envelope-v1.json")).unwrap();

        let (usdc, asset) = stage::usdc(&env);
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
        env.register_at(&rewards, RewardsContract, (&admin, &operator, &pool));
        let pocket = Address::from_str(&env, fixture["pocket"]["contract"].as_str().unwrap());
        env.register_at(&pocket, PocketContract, (&admin, &pool));

        let payer = stage::contract(&env, "payer");
        token::StellarAssetClient::new(&env, &usdc).mint(&payer, &PAYER_FUNDS);

        let territory = stage::territory(&env);
        PoolContractClient::new(&env, &pool)
            .register_territory(&territory, &String::from_str(&env, stage::TERRITORY_NAME));
        let account_merchant = stage::account(&env, "pocket/merchant");
        let contract_merchant = stage::contract(&env, "pocket/merchant-contract");

        // Desde aquí, nadie firma nada que el test no pida.
        env.mock_auths(&[]);
        let world = World {
            env,
            fixture,
            admin,
            pocket,
            pool,
            rewards,
            usdc,
            asset,
            territory,
            payer,
            account_merchant,
            contract_merchant,
        };
        world.open_account(&world.account_merchant);
        world.verify(&world.account_merchant);
        world.verify(&world.contract_merchant);
        world
    }

    /// El escenario con el bolsillo de `args` ya abierto.
    pub fn opened() -> World {
        let world = World::new();
        world.open(&world.args()).unwrap();
        world
    }

    /// El mismo escenario con otro `pocket`, que cobra por ese Pool.
    pub fn through(&self, pool: &Address) -> World {
        World {
            pocket: self.env.register(PocketContract, (&self.admin, pool)),
            pool: pool.clone(),
            ..self.clone()
        }
    }

    /// Lo que se haga en el Pool, con todas las firmas que pida. Después las retira.
    pub fn in_pool<T>(&self, call: impl FnOnce(PoolContractClient) -> T) -> T {
        self.env.mock_all_auths();
        let result = call(PoolContractClient::new(&self.env, &self.pool));
        self.env.mock_auths(&[]);
        result
    }

    /// Otra persona que paga, con los mismos fondos que `payer`.
    pub fn another_payer(&self) -> Address {
        let payer = stage::contract(&self.env, "another payer");
        self.env.mock_all_auths();
        token::StellarAssetClient::new(&self.env, &self.usdc).mint(&payer, &PAYER_FUNDS);
        self.env.mock_auths(&[]);
        payer
    }

    /// Una cuenta `G…` tiene que existir y aceptar el activo antes de poder recibirlo.
    pub fn open_account(&self, account: &Address) {
        stage::open_account(&self.env, account);
        stage::open_trustline(&self.env, account, &self.asset);
    }

    pub fn verify(&self, merchant: &Address) {
        self.in_pool(|pool| {
            pool.register_merchant(
                merchant,
                &self.territory,
                &String::from_str(&self.env, "Café"),
                &Symbol::new(&self.env, "cafe"),
                &4596,
                &-74072,
                &BytesN::from_array(&self.env, &[7; 32]),
            )
        });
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
            cap: units(&pocket["cap"]),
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

    /// Los sobres de los vectores: `valid` o `invalid`.
    pub fn vectors(&self, kind: &str) -> &[Value] {
        self.fixture["envelopes"][kind].as_array().unwrap()
    }

    /// Un sobre de los vectores. Es para el bolsillo de `args`.
    pub fn envelope(&self, vector: &Value) -> Envelope {
        Envelope {
            pocket_id: self.args().pocket_id,
            key_index: vector["keyIndex"].as_u64().unwrap() as u32,
            merchant: Address::from_str(&self.env, vector["merchant"].as_str().unwrap()),
            amount: units(&vector["amount"]),
            contribute: vector["contribute"].as_bool().unwrap(),
            signature: self.bytes(&vector["signature"]),
        }
    }

    /// Los bytes que el contrato rearma para ese sobre.
    pub fn message(&self, envelope: &Envelope) -> Bytes {
        self.env.as_contract(&self.pocket, || {
            envelope_message(
                &self.env,
                &envelope.pocket_id,
                envelope.key_index,
                &envelope.merchant,
                envelope.amount,
                envelope.contribute,
            )
        })
    }

    pub fn digest(&self, envelope: &Envelope) -> BytesN<32> {
        self.env.crypto().sha256(&self.message(envelope)).to_bytes()
    }

    /// Un sobre para el bolsillo de `args`, firmado por su llave.
    pub fn sign(
        &self,
        key_index: u32,
        merchant: &Address,
        amount: i128,
        contribute: bool,
    ) -> Envelope {
        self.signed(Envelope {
            pocket_id: self.args().pocket_id,
            key_index,
            merchant: merchant.clone(),
            amount,
            contribute,
            signature: BytesN::from_array(&self.env, &[0; 64]),
        })
    }

    /// El mismo sobre, firmado como lo firma la app: por la llave de su índice y con s en la mitad
    /// baja. Las claves privadas de los vectores son públicas.
    pub fn signed(&self, envelope: Envelope) -> Envelope {
        let name = format!("raiz/vectors/pocket/key/{}", envelope.key_index);
        let secret = stage::sha256(&self.env, &name).to_array();
        let key = SigningKey::from_slice(&secret).unwrap();
        let message: std::vec::Vec<u8> = self.message(&envelope).iter().collect();
        let signature: Signature = key.sign(&message);
        let signature = signature.normalize_s().unwrap_or(signature);
        Envelope {
            signature: BytesN::from_array(&self.env, &signature.to_bytes().into()),
            ..envelope
        }
    }

    pub fn redeem(&self, envelope: &Envelope) -> Result<i128, Failure> {
        let result = self.client().try_redeem(
            &envelope.pocket_id,
            &envelope.key_index,
            &envelope.merchant,
            &envelope.amount,
            &envelope.contribute,
            &envelope.signature,
        );
        result.map(|contribution| contribution.unwrap())
    }

    pub fn refund(&self, pocket_id: &BytesN<32>) -> Result<i128, Failure> {
        let result = self.client().try_refund(pocket_id);
        result.map(|amount| amount.unwrap())
    }

    /// El estado de una llave del bolsillo de `args`.
    pub fn key_state(&self, key_index: u32) -> KeyState {
        let status = self.client().status(&self.args().pocket_id);
        status.keys.get(key_index).unwrap().state
    }
}

/// Un monto de los vectores.
pub fn units(value: &Value) -> i128 {
    value.as_str().unwrap().parse().unwrap()
}

pub fn decode(hex: &Value) -> std::vec::Vec<u8> {
    let hex = hex.as_str().unwrap();
    (0..hex.len())
        .step_by(2)
        .map(|at| u8::from_str_radix(&hex[at..at + 2], 16).unwrap())
        .collect()
}
