//! El pool de Blend falso que necesita el adapter: copia del de `treasury/src/test.rs` (los
//! módulos de test de los contratos son `#[cfg(test)]` y no se pueden usar desde aquí). Es nativo:
//! lo que se prueba sobre su Wasm son los cinco contratos de RAÍZ, no Blend.

use soroban_sdk::{contract, contractimpl, contracttype, token, Address, Env, Map, Vec};

const MOCK_SCALAR_12: i128 = 1_000_000_000_000;
const MOCK_IDX: u32 = 3;

#[contracttype]
#[derive(Clone)]
pub struct Request {
    pub request_type: u32,
    pub address: Address,
    pub amount: i128,
}

#[contracttype]
#[derive(Clone)]
pub struct Positions {
    pub liabilities: Map<u32, i128>,
    pub collateral: Map<u32, i128>,
    pub supply: Map<u32, i128>,
}

#[contracttype]
#[derive(Clone)]
pub struct ReserveConfig {
    pub index: u32,
    pub decimals: u32,
    pub c_factor: u32,
    pub l_factor: u32,
    pub util: u32,
    pub max_util: u32,
    pub r_base: u32,
    pub r_one: u32,
    pub r_two: u32,
    pub r_three: u32,
    pub reactivity: u32,
    pub supply_cap: i128,
    pub enabled: bool,
}

#[contracttype]
#[derive(Clone)]
pub struct ReserveData {
    pub d_rate: i128,
    pub b_rate: i128,
    pub ir_mod: i128,
    pub b_supply: i128,
    pub d_supply: i128,
    pub backstop_credit: i128,
    pub last_time: u64,
}

#[contracttype]
#[derive(Clone)]
pub struct Reserve {
    pub asset: Address,
    pub config: ReserveConfig,
    pub data: ReserveData,
    pub scalar: i128,
}

#[contracttype]
#[derive(Clone)]
pub struct PoolConfig {
    pub oracle: Address,
    pub min_collateral: i128,
    pub bstop_rate: u32,
    pub status: u32,
    pub max_positions: u32,
}

#[contracttype]
#[derive(Clone)]
pub enum MBKey {
    Usdc,
    Blnd,
    BRate,
    IrMod,
    BSupply,
    DSupply,
    BstopRate,
    BTokens(Address),
    BlndAmount,
}

#[contract]
pub struct MockBlendPool;

#[contractimpl]
impl MockBlendPool {
    pub fn initialize(env: Env, usdc: Address, blnd: Address) {
        env.storage().instance().set(&MBKey::Usdc, &usdc);
        env.storage().instance().set(&MBKey::Blnd, &blnd);
        env.storage().instance().set(&MBKey::BRate, &MOCK_SCALAR_12);
        env.storage().instance().set(&MBKey::IrMod, &10_000_000i128);
        env.storage().instance().set(&MBKey::BSupply, &0i128);
        env.storage().instance().set(&MBKey::DSupply, &0i128);
        env.storage()
            .instance()
            .set(&MBKey::BstopRate, &2_000_000u32);
        env.storage().instance().set(&MBKey::BlndAmount, &0i128);
    }

    pub fn set_b_rate(env: Env, rate: i128) {
        env.storage().instance().set(&MBKey::BRate, &rate);
    }

    pub fn submit(
        env: Env,
        from: Address,
        spender: Address,
        to: Address,
        requests: Vec<Request>,
    ) -> Positions {
        spender.require_auth();
        if from != spender {
            from.require_auth();
        }
        let usdc_addr: Address = env.storage().instance().get(&MBKey::Usdc).unwrap();
        let usdc = token::Client::new(&env, &usdc_addr);
        let b_rate: i128 = env
            .storage()
            .instance()
            .get(&MBKey::BRate)
            .unwrap_or(MOCK_SCALAR_12);
        let me = env.current_contract_address();

        for req in requests.iter() {
            if req.request_type == 0 {
                usdc.transfer(&spender, &me, &req.amount);
                let b_tokens = req.amount * MOCK_SCALAR_12 / b_rate;
                let key = MBKey::BTokens(from.clone());
                let current: i128 = env.storage().persistent().get(&key).unwrap_or(0);
                env.storage().persistent().set(&key, &(current + b_tokens));
                let bs: i128 = env.storage().instance().get(&MBKey::BSupply).unwrap_or(0);
                env.storage()
                    .instance()
                    .set(&MBKey::BSupply, &(bs + b_tokens));
            } else if req.request_type == 1 {
                let key = MBKey::BTokens(from.clone());
                let current: i128 = env.storage().persistent().get(&key).unwrap_or(0);
                let b_needed = (req.amount * MOCK_SCALAR_12 + b_rate - 1) / b_rate;
                let (b_burn, transfer_amount) = if b_needed >= current {
                    (current, current * b_rate / MOCK_SCALAR_12)
                } else {
                    (b_needed, req.amount)
                };
                usdc.transfer(&me, &to, &transfer_amount);
                env.storage().persistent().set(&key, &(current - b_burn));
                let bs: i128 = env.storage().instance().get(&MBKey::BSupply).unwrap_or(0);
                env.storage()
                    .instance()
                    .set(&MBKey::BSupply, &(bs - b_burn));
            }
        }

        Self::get_positions(env.clone(), from)
    }

    pub fn get_positions(env: Env, address: Address) -> Positions {
        let b_tokens: i128 = env
            .storage()
            .persistent()
            .get(&MBKey::BTokens(address))
            .unwrap_or(0);
        let mut supply = Map::new(&env);
        supply.set(MOCK_IDX, b_tokens);
        Positions {
            liabilities: Map::new(&env),
            collateral: Map::new(&env),
            supply,
        }
    }

    pub fn get_reserve(env: Env, asset: Address) -> Reserve {
        let b_rate: i128 = env
            .storage()
            .instance()
            .get(&MBKey::BRate)
            .unwrap_or(MOCK_SCALAR_12);
        let ir_mod: i128 = env
            .storage()
            .instance()
            .get(&MBKey::IrMod)
            .unwrap_or(10_000_000);
        let b_supply: i128 = env.storage().instance().get(&MBKey::BSupply).unwrap_or(0);
        let d_supply: i128 = env.storage().instance().get(&MBKey::DSupply).unwrap_or(0);
        Reserve {
            asset,
            config: ReserveConfig {
                index: MOCK_IDX,
                decimals: 7,
                c_factor: 0,
                l_factor: 0,
                util: 7_500_000,
                max_util: 9_500_000,
                r_base: 100_000,
                r_one: 500_000,
                r_two: 5_000_000,
                r_three: 15_000_000,
                reactivity: 20,
                supply_cap: i128::MAX,
                enabled: true,
            },
            data: ReserveData {
                d_rate: MOCK_SCALAR_12,
                b_rate,
                ir_mod,
                b_supply,
                d_supply,
                backstop_credit: 0,
                last_time: env.ledger().timestamp(),
            },
            scalar: 10_000_000,
        }
    }

    pub fn get_config(env: Env) -> PoolConfig {
        let bstop_rate: u32 = env.storage().instance().get(&MBKey::BstopRate).unwrap_or(0);
        PoolConfig {
            oracle: env.current_contract_address(),
            min_collateral: 0,
            bstop_rate,
            status: 6,
            max_positions: 4,
        }
    }

    pub fn claim(env: Env, from: Address, reserve_token_ids: Vec<u32>, to: Address) -> i128 {
        from.require_auth();
        let _ = reserve_token_ids;
        let amount: i128 = env
            .storage()
            .instance()
            .get(&MBKey::BlndAmount)
            .unwrap_or(0);
        if amount > 0 {
            let blnd_addr: Address = env.storage().instance().get(&MBKey::Blnd).unwrap();
            let blnd = token::Client::new(&env, &blnd_addr);
            blnd.transfer(&env.current_contract_address(), &to, &amount);
        }
        amount
    }
}
