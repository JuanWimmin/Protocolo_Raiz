//! CT-UPG (sección 7.2.6 del plan del SOW 2): la actualización de los cinco contratos, probada
//! sobre su Wasm compilado.
//!
//! Cada contrato se registra desde `target/wasm/<contrato>.wasm`, se le escribe estado y se
//! actualiza a `target/wasm-fixture/<contrato>.wasm`. Ese segundo Wasm es el mismo contrato
//! compilado con la feature `upgrade-fixture`, que solo cambia `version()`: de 2 a 3.
//! `scripts/test.sh` compila los dos juegos antes de `cargo test`; sin ellos, estos tests fallan
//! diciendo cuál falta.
//!
//! Los cinco se registran juntos, como en el despliegue (D-25): sus IDs se eligen antes de
//! registrar ninguno. Se llaman entre sí, y el estado de cada uno sale de usarlos juntos.
//!
//! `pocket`, el del pago diferido, no se despliega con ellos: su test está en `pocket.rs`.

mod blend;
mod pocket;

use blend::{MockBlendPool, MockBlendPoolClient};
use governance::GovernanceContractClient;
use pool::PoolContractClient;
use raiz_common::testutils::{
    code_ttl, events_of, instance_ttl, jump, max_ttl, new_entry_ttl, operator_step, sign,
    sign_nothing, testnet_ttl, wire_event, WireEvent,
};
use rewards::RewardsContractClient;
use soroban_sdk::{
    testutils::{Address as _, AuthorizedFunction, AuthorizedInvocation, Ledger as _},
    token,
    xdr::ScVal,
    Address, Bytes, BytesN, Env, IntoVal, Map, String, Symbol, TryFromVal, Val, Vec,
};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::PathBuf;
use treasury::TreasuryContractClient;
use yield_adapter::BlendAdapterClient;

const DAY: u64 = 86_400;

/// Los cinco contratos, por el nombre de su Wasm.
const CONTRACTS: [&str; 5] = ["pool", "governance", "treasury", "rewards", "yield_adapter"];

/// El error del host cuando falta la firma que pide `require_auth`.
const NO_AUTH: &str = "HostError: Error(Auth, InvalidAction)";

/// El error del host cuando el Wasm no está subido.
const NO_WASM: &str = "HostError: Error(Storage, MissingValue)";

/// Los bytes de `contracts/target/<set>/<contract>.wasm`. Si falta, el test falla diciendo cómo
/// compilarlo.
fn wasm(set: &str, contract: &str) -> std::vec::Vec<u8> {
    let path = [env!("CARGO_MANIFEST_DIR"), "..", "target", set]
        .iter()
        .collect::<PathBuf>()
        .join(format!("{contract}.wasm"));
    std::fs::read(&path).unwrap_or_else(|error| {
        panic!(
            "falta {} ({error}). Estos tests usan los Wasm compilados: desde contracts/, \
             `bash scripts/test.sh` compila los dos juegos y corre todos los tests",
            path.display()
        )
    })
}

/// Un valor como viaja en cadena, para comparar lecturas de tipos distintos.
fn scval(env: &Env, value: impl IntoVal<Env, Val>) -> ScVal {
    ScVal::try_from_val(env, &value.into_val(env)).unwrap()
}

/// `upgraded` de la tabla de 4.2, escrito a mano: sin más temas que el nombre, y el hash en el
/// mapa de datos.
fn upgraded(env: &Env, wasm_hash: &BytesN<32>) -> WireEvent {
    let mut data: Map<Symbol, Val> = Map::new(env);
    data.set(Symbol::new(env, "wasm_hash"), wasm_hash.to_val());
    wire_event(env, (Symbol::new(env, "upgraded"),), data)
}

/// Los cinco contratos, desplegados desde su Wasm, y lo que el escenario dejó escrito en ellos.
struct World {
    env: Env,
    admin: Address,
    operator: Address,
    stranger: Address,
    usdc: Address,
    blend: Address,
    pool: Address,
    governance: Address,
    treasury: Address,
    rewards: Address,
    adapter: Address,
    territory: BytesN<32>,
    merchant: Address,
    payer: Address,
    residents: [Address; 3],
    /// El admin del territorio, que emite sus credenciales desde que se nombró.
    territory_admin: Address,
    /// Una propuesta aprobada y ejecutada.
    executed: u64,
    /// Una propuesta que sigue abierta, con un voto.
    open: u64,
    reward: u64,
    redemption: u64,
}

impl World {
    /// Despliega los cinco desde `target/wasm/` y escribe en cada uno estado representativo:
    /// - en el Pool, un territorio, un comercio y un pago;
    /// - en Rewards, puntos, un premio y un canje;
    /// - en Governance, tres credenciales, el admin del territorio, una propuesta ejecutada y otra
    ///   abierta con un voto;
    /// - en el Treasury, una ejecución;
    /// - en el adapter, un depósito.
    fn new() -> World {
        let env = Env::default();
        testnet_ttl(&env);
        env.mock_all_auths();
        let admin = Address::generate(&env);
        let operator = Address::generate(&env);
        let stranger = Address::generate(&env);

        let usdc = env
            .register_stellar_asset_contract_v2(admin.clone())
            .address();
        let blnd = env
            .register_stellar_asset_contract_v2(admin.clone())
            .address();
        let blend = env.register(MockBlendPool, ());
        MockBlendPoolClient::new(&env, &blend).initialize(&usdc, &blnd);

        // Los IDs, antes de registrar ninguno: cada constructor recibe los de los demás.
        let pool = Address::generate(&env);
        let governance = Address::generate(&env);
        let treasury = Address::generate(&env);
        let rewards = Address::generate(&env);
        let adapter = Address::generate(&env);
        env.register_at(
            &pool,
            wasm("wasm", "pool").as_slice(),
            (&admin, &operator, &usdc, &treasury, &rewards, &adapter),
        );
        env.register_at(
            &governance,
            wasm("wasm", "governance").as_slice(),
            (&admin, &operator, &treasury),
        );
        env.register_at(
            &treasury,
            wasm("wasm", "treasury").as_slice(),
            (&admin, &pool, &governance),
        );
        env.register_at(
            &rewards,
            wasm("wasm", "rewards").as_slice(),
            (&admin, &operator, &pool),
        );
        env.register_at(
            &adapter,
            wasm("wasm", "yield_adapter").as_slice(),
            (&admin, &pool, &blend, &usdc),
        );

        // Pool: un territorio, un comercio y un pago de 100 USDC con aporte (2 USDC al fondo y
        // 200 puntos al pagador).
        let territory = BytesN::from_array(&env, &[7; 32]);
        let pool_client = PoolContractClient::new(&env, &pool);
        pool_client.register_territory(&territory, &String::from_str(&env, "La Candelaria"));
        let merchant = Address::generate(&env);
        pool_client.register_merchant(
            &merchant,
            &territory,
            &String::from_str(&env, "Cafe de la esquina"),
            &Symbol::new(&env, "cafe"),
            &4_597,
            &-74_073,
            &BytesN::from_array(&env, &[9; 32]),
        );
        let payer = Address::generate(&env);
        token::StellarAssetClient::new(&env, &usdc).mint(&payer, &2_000_000_000);
        assert_eq!(
            pool_client.pay_merchant(&payer, &merchant, &1_000_000_000, &true),
            20_000_000
        );

        // Rewards: un premio y su canje, que gasta 50 de los 200 puntos.
        let rewards_client = RewardsContractClient::new(&env, &rewards);
        let reward = rewards_client.register_reward(
            &territory,
            &String::from_str(&env, "Mochila tejida"),
            &Address::generate(&env),
            &50,
            &3,
            &String::from_str(&env, "ipfs://mochila"),
        );
        let redemption = rewards_client.redeem(&payer, &reward);
        assert_eq!(rewards_client.get_points(&payer), 150);

        // Governance: tres credenciales, una propuesta que se aprueba y otra que sigue abierta
        // con un voto.
        let governance_client = GovernanceContractClient::new(&env, &governance);
        let residents: [Address; 3] = core::array::from_fn(|_| Address::generate(&env));
        for resident in &residents {
            governance_client.issue_credential(&operator, resident, &territory);
        }
        // Desde aquí, las credenciales del territorio las emite su admin y no el operador.
        let territory_admin = Address::generate(&env);
        governance_client.set_territory_admin(&territory, &territory_admin);
        let recipient = Address::generate(&env);
        let executed = governance_client.create_proposal(
            &residents[0],
            &territory,
            &String::from_str(&env, "Bancas para la plaza"),
            &5_000_000,
            &recipient,
            &3,
        );
        governance_client.vote(&residents[0], &executed, &true);
        governance_client.vote(&residents[1], &executed, &true);
        let open = governance_client.create_proposal(
            &residents[1],
            &territory,
            &String::from_str(&env, "Luces del parque"),
            &1_000_000,
            &recipient,
            &14,
        );
        governance_client.vote(&residents[2], &open, &true);

        // Treasury: la propuesta aprobada se ejecuta cuando cierra.
        env.ledger().with_mut(|ledger| ledger.timestamp += 4 * DAY);
        let treasury_client = TreasuryContractClient::new(&env, &treasury);
        treasury_client.execute_proposal(&executed);
        assert_eq!(treasury_client.get_execution_count(&territory), 1);

        // Adapter: el operador invierte 1 de los 1,5 USDC que quedan en el fondo.
        pool_client.deposit_idle_to_vault(&operator, &territory, &10_000_000);
        assert!(pool_client.get_vault_shares(&territory) > 0);

        World {
            env,
            admin,
            operator,
            stranger,
            usdc,
            blend,
            pool,
            governance,
            treasury,
            rewards,
            adapter,
            territory,
            merchant,
            payer,
            residents,
            territory_admin,
            executed,
            open,
            reward,
            redemption,
        }
    }

    fn address(&self, contract: &str) -> &Address {
        match contract {
            "pool" => &self.pool,
            "governance" => &self.governance,
            "treasury" => &self.treasury,
            "rewards" => &self.rewards,
            "yield_adapter" => &self.adapter,
            _ => unreachable!("{contract} no es un contrato de RAÍZ"),
        }
    }

    fn pool_client(&self) -> PoolContractClient<'_> {
        PoolContractClient::new(&self.env, &self.pool)
    }

    fn governance_client(&self) -> GovernanceContractClient<'_> {
        GovernanceContractClient::new(&self.env, &self.governance)
    }

    fn treasury_client(&self) -> TreasuryContractClient<'_> {
        TreasuryContractClient::new(&self.env, &self.treasury)
    }

    fn rewards_client(&self) -> RewardsContractClient<'_> {
        RewardsContractClient::new(&self.env, &self.rewards)
    }

    fn adapter_client(&self) -> BlendAdapterClient<'_> {
        BlendAdapterClient::new(&self.env, &self.adapter)
    }

    /// Lo que devuelven las lecturas de `contract` sobre el estado del escenario.
    fn reads(&self, contract: &str) -> std::vec::Vec<ScVal> {
        let env = &self.env;
        let territory = &self.territory;
        match contract {
            "pool" => {
                let c = self.pool_client();
                std::vec![
                    scval(env, c.config()),
                    scval(env, c.get_territory(territory)),
                    scval(env, c.get_merchant(&self.merchant)),
                    scval(env, c.list_territories()),
                    scval(env, c.list_merchants(territory, &0, &50)),
                    scval(env, c.get_pool_balance(territory)),
                    scval(env, c.get_vault_shares(territory)),
                    scval(env, c.get_vault_value(territory)),
                ]
            }
            "governance" => {
                let c = self.governance_client();
                std::vec![
                    scval(env, c.config()),
                    scval(env, c.get_credential(&self.residents[0])),
                    scval(env, c.get_credential(&self.residents[1])),
                    scval(env, c.get_credential(&self.residents[2])),
                    scval(env, c.get_census(territory)),
                    scval(env, c.get_proposal(&self.executed)),
                    scval(env, c.get_proposal(&self.open)),
                    scval(env, c.list_active_proposals(territory)),
                ]
            }
            "treasury" => {
                let c = self.treasury_client();
                std::vec![
                    scval(env, c.config()),
                    scval(env, c.get_execution(&0)),
                    scval(env, c.get_execution_log(territory)),
                    scval(env, c.get_execution_count(territory)),
                ]
            }
            "rewards" => {
                let c = self.rewards_client();
                std::vec![
                    scval(env, c.config()),
                    scval(env, c.get_points(&self.payer)),
                    scval(env, c.get_reward(&self.reward)),
                    scval(env, c.get_redemption(&self.redemption)),
                    scval(env, c.list_rewards(territory)),
                ]
            }
            "yield_adapter" => {
                let c = self.adapter_client();
                std::vec![
                    scval(env, c.config()),
                    scval(env, c.shares_of(territory)),
                    scval(env, c.total_shares()),
                    scval(env, c.value_of(territory)),
                    scval(env, c.apy_hint()),
                ]
            }
            _ => unreachable!("{contract} no es un contrato de RAÍZ"),
        }
    }

    fn config(&self, contract: &str) -> ScVal {
        let env = &self.env;
        match contract {
            "pool" => scval(env, self.pool_client().config()),
            "governance" => scval(env, self.governance_client().config()),
            "treasury" => scval(env, self.treasury_client().config()),
            "rewards" => scval(env, self.rewards_client().config()),
            "yield_adapter" => scval(env, self.adapter_client().config()),
            _ => unreachable!("{contract} no es un contrato de RAÍZ"),
        }
    }

    /// `version()` de `contract`.
    fn version(&self, contract: &str) -> u32 {
        self.version_at(self.address(contract))
    }

    fn version_at(&self, address: &Address) -> u32 {
        self.env.invoke_contract(
            address,
            &Symbol::new(&self.env, "version"),
            Vec::new(&self.env),
        )
    }

    /// Sube el Wasm de `contract` compilado con `upgrade-fixture` y devuelve su hash.
    fn upload_fixture(&self, contract: &str) -> BytesN<32> {
        self.env.deployer().upload_contract_wasm(Bytes::from_slice(
            &self.env,
            &wasm("wasm-fixture", contract),
        ))
    }

    fn upgrade(
        &self,
        contract: &str,
        signer: Option<&Address>,
        wasm_hash: &BytesN<32>,
    ) -> Result<(), std::string::String> {
        self.upgrade_at(self.address(contract), signer, wasm_hash)
    }

    /// `upgrade(wasm_hash)` en el contrato `address`, con la firma de `signer` y ninguna otra; sin
    /// ninguna, si es `None`. Si falla, devuelve la primera línea del error del host.
    //
    // Va por `invoke_contract` y no por `try_invoke_contract`: el host reduce a
    // `Error(Context, InvalidAction)` todo error que llegue a `try_call` y no sea del contrato, y
    // estos tests quieren ver cuál es (la firma o el Wasm que falta). `invoke_contract` hace
    // panic con el error entero cuando el host ya deshizo la llamada, así que el entorno sigue
    // sirviendo.
    fn upgrade_at(
        &self,
        address: &Address,
        signer: Option<&Address>,
        wasm_hash: &BytesN<32>,
    ) -> Result<(), std::string::String> {
        let env = &self.env;
        let args: Vec<Val> = (wasm_hash.clone(),).into_val(env);
        match signer {
            Some(signer) => sign(env, signer, address, "upgrade", args.clone()),
            None => sign_nothing(env),
        }
        catch_unwind(AssertUnwindSafe(|| {
            env.invoke_contract::<()>(address, &Symbol::new(env, "upgrade"), args)
        }))
        .map_err(|panic| {
            let message = panic
                .downcast_ref::<std::string::String>()
                .map_or("", std::string::String::as_str);
            message.lines().next().unwrap_or_default().to_owned()
        })
    }
}

/// CT-UPG-01 a 05 para `contract`:
/// - quien no es admin no puede actualizarlo, tampoco el operador: falta la firma del admin;
/// - el admin sí, con una firma que cubre solo `upgrade(wasm_hash)`, y se emite `upgraded`;
/// - después, `version()` dice 3 y el estado se lee igual que antes.
fn upgrade_keeps_the_state(contract: &str) -> World {
    let w = World::new();
    let env = &w.env;
    let wasm_hash = w.upload_fixture(contract);
    let before = w.reads(contract);
    assert_eq!(w.version(contract), 2, "{contract}");

    for (who, signer) in [
        ("el operador", Some(&w.operator)),
        ("otra cuenta", Some(&w.stranger)),
        ("nadie", None),
    ] {
        assert_eq!(
            w.upgrade(contract, signer, &wasm_hash),
            Err(NO_AUTH.into()),
            "{contract}: con la firma de {who} no se actualiza"
        );
        assert_eq!(w.version(contract), 2, "{contract}");
    }

    assert_eq!(w.upgrade(contract, Some(&w.admin), &wasm_hash), Ok(()));
    assert_eq!(
        env.auths(),
        std::vec![(
            w.admin.clone(),
            AuthorizedInvocation {
                function: AuthorizedFunction::Contract((
                    w.address(contract).clone(),
                    Symbol::new(env, "upgrade"),
                    (wasm_hash.clone(),).into_val(env),
                )),
                sub_invocations: std::vec![],
            }
        )],
        "{contract}: el admin firma esta llamada y nada más"
    );
    assert_eq!(
        events_of(env, w.address(contract)),
        std::vec![upgraded(env, &wasm_hash)],
        "{contract}"
    );
    assert_eq!(w.version(contract), 3, "{contract}");
    assert_eq!(
        w.reads(contract),
        before,
        "{contract}: el estado se lee igual que antes de actualizar"
    );
    w
}

#[test]
fn ct_upg_01_pool() {
    upgrade_keeps_the_state("pool");
}

#[test]
fn ct_upg_02_governance() {
    let w = upgrade_keeps_the_state("governance");
    // El voto también sigue, aunque no tenga lectura: quien votó no puede votar otra vez.
    let env = &w.env;
    sign(
        env,
        &w.residents[2],
        &w.governance,
        "vote",
        (&w.residents[2], w.open, true).into_val(env),
    );
    assert_eq!(
        w.governance_client()
            .try_vote(&w.residents[2], &w.open, &true),
        Err(Ok(governance::Error::AlreadyVoted))
    );
}

#[test]
fn ct_upg_03_treasury() {
    upgrade_keeps_the_state("treasury");
}

#[test]
fn ct_upg_04_rewards() {
    upgrade_keeps_the_state("rewards");
}

#[test]
fn ct_upg_05_yield_adapter() {
    upgrade_keeps_the_state("yield_adapter");
}

/// CT-UPG-06: actualizados los cinco, `config()` devuelve las mismas referencias y los mismos
/// roles, y los cinco siguen funcionando juntos con el código nuevo.
#[test]
fn ct_upg_06_after_upgrading_the_five_references_and_roles_stay() {
    let w = World::new();
    let env = &w.env;
    let before: std::vec::Vec<ScVal> = CONTRACTS.iter().map(|c| w.config(c)).collect();
    let first_execution = scval(env, w.treasury_client().get_execution(&0));
    for contract in CONTRACTS {
        let wasm_hash = w.upload_fixture(contract);
        assert_eq!(
            w.upgrade(contract, Some(&w.admin), &wasm_hash),
            Ok(()),
            "{contract}"
        );
        assert_eq!(w.version(contract), 3, "{contract}");
    }
    let after: std::vec::Vec<ScVal> = CONTRACTS.iter().map(|c| w.config(c)).collect();
    assert_eq!(after, before);

    // Lo que dicen, escrito a mano: las referencias y los roles del despliegue.
    let pool = w.pool_client().config();
    assert_eq!(
        (pool.admin, pool.operator, pool.asset),
        (w.admin.clone(), w.operator.clone(), w.usdc.clone())
    );
    assert_eq!(
        (pool.treasury, pool.rewards, pool.yield_adapter),
        (w.treasury.clone(), w.rewards.clone(), w.adapter.clone())
    );
    let governance = w.governance_client().config();
    assert_eq!(
        (governance.admin, governance.operator, governance.treasury),
        (w.admin.clone(), w.operator.clone(), w.treasury.clone())
    );
    let treasury = w.treasury_client().config();
    assert_eq!(
        (treasury.admin, treasury.pool, treasury.governance),
        (w.admin.clone(), w.pool.clone(), w.governance.clone())
    );
    let rewards = w.rewards_client().config();
    assert_eq!(
        (rewards.admin, rewards.operator, rewards.pool),
        (w.admin.clone(), w.operator.clone(), w.pool.clone())
    );
    let adapter = w.adapter_client().config();
    assert_eq!(
        (
            adapter.admin,
            adapter.pool,
            adapter.blend_pool,
            adapter.asset
        ),
        (
            w.admin.clone(),
            w.pool.clone(),
            w.blend.clone(),
            w.usdc.clone()
        )
    );

    // Con el código nuevo, un pago sigue sumando al fondo y dando puntos...
    env.mock_all_auths();
    let points = w.rewards_client().get_points(&w.payer);
    assert_eq!(
        w.pool_client()
            .pay_merchant(&w.payer, &w.merchant, &500_000_000, &true),
        10_000_000
    );
    assert_eq!(w.rewards_client().get_points(&w.payer), points + 100);
    // ...el operador rescata lo invertido, que vuelve 1:1 del adapter y de Blend porque el
    // `b_rate` no cambió...
    let pool = w.pool_client();
    let shares = pool.get_vault_shares(&w.territory);
    let invested = pool.get_vault_value(&w.territory);
    let balance = pool.get_pool_balance(&w.territory);
    pool.redeem_from_vault(&w.operator, &w.territory, &shares);
    assert_eq!(pool.get_vault_shares(&w.territory), 0);
    assert_eq!(pool.get_pool_balance(&w.territory), balance + invested);
    // ...y la propuesta abierta se aprueba y el Treasury la ejecuta.
    w.governance_client().vote(&w.residents[0], &w.open, &true);
    env.ledger().with_mut(|ledger| ledger.timestamp += 11 * DAY);
    w.treasury_client().execute_proposal(&w.open);
    assert_eq!(w.treasury_client().get_execution_count(&w.territory), 2);
    // La ejecución de antes sigue igual, y la nueva es la de la propuesta abierta.
    assert_eq!(
        scval(env, w.treasury_client().get_execution(&0)),
        first_execution
    );
    let second = w
        .treasury_client()
        .get_execution(&1)
        .expect("la ejecución 1");
    assert_eq!(second.proposal_id, w.open);

    // Los contadores siguen donde estaban: una propuesta y un premio nuevos llevan el número
    // siguiente al último de antes de actualizar.
    let next = w.governance_client().create_proposal(
        &w.residents[2],
        &w.territory,
        &String::from_str(env, "Huerta comunitaria"),
        &1_000_000,
        &Address::generate(env),
        &3,
    );
    assert_eq!(next, w.open + 1);
    let reward = w.rewards_client().register_reward(
        &w.territory,
        &String::from_str(env, "Taza de barro"),
        &Address::generate(env),
        &10,
        &1,
        &String::from_str(env, "ipfs://taza"),
    );
    assert_eq!(reward, w.reward + 1);
    assert_eq!(
        w.rewards_client().redeem(&w.payer, &reward),
        w.redemption + 1
    );

    // El admin del territorio, nombrado antes de actualizar, sigue emitiendo sus credenciales,
    // y el operador sigue sin poder.
    let newcomer = Address::generate(env);
    let census = w.governance_client().get_census(&w.territory);
    assert_eq!(
        w.governance_client()
            .try_issue_credential(&w.operator, &newcomer, &w.territory),
        Err(Ok(governance::Error::Unauthorized))
    );
    w.governance_client()
        .issue_credential(&w.territory_admin, &newcomer, &w.territory);
    assert_eq!(w.governance_client().get_census(&w.territory), census + 1);
}

/// Actualizar a un hash que nadie subió falla en el host y no cambia nada.
#[test]
fn ct_upg_a_wasm_that_was_never_uploaded_changes_nothing() {
    let w = World::new();
    let missing = BytesN::from_array(&w.env, &[0xab; 32]);
    for contract in CONTRACTS {
        let before = w.reads(contract);
        assert_eq!(
            w.upgrade(contract, Some(&w.admin), &missing),
            Err(NO_WASM.into()),
            "{contract}"
        );
        assert_eq!(w.version(contract), 2, "{contract}");
        assert_eq!(w.reads(contract), before, "{contract}");
    }
}

/// `upgrade` es una llamada del admin: sube la instancia y el Wasm nuevo un paso de operador
/// (D-24 a), y no toca la entrada del Wasm anterior. El host apunta la instancia al Wasm nuevo en
/// el momento, así que la extensión del final de la llamada ya es la de ese Wasm, que nació con el
/// TTL mínimo de la red.
#[test]
fn ct_upg_ttl_upgrade_extends_the_instance_and_the_new_wasm_one_operator_step() {
    let w = World::new();
    let env = &w.env;
    // Otro Treasury con el mismo Wasm comparte la entrada de código del primero: con él se lee el
    // TTL del Wasm anterior cuando el primero ya no lo usa.
    let twin = env.register(
        wasm("wasm", "treasury").as_slice(),
        (&w.admin, &w.pool, &w.governance),
    );
    let max = max_ttl(env);
    jump(env, max / 2);
    let old_wasm = code_ttl(env, &twin);
    assert_eq!(old_wasm, max - max / 2);
    assert_eq!(instance_ttl(env, &w.treasury), max - max / 2);

    let wasm_hash = w.upload_fixture("treasury");
    assert_eq!(w.upgrade("treasury", Some(&w.admin), &wasm_hash), Ok(()));
    let step = operator_step(env);
    assert_eq!(
        instance_ttl(env, &w.treasury),
        max - max / 2 + step,
        "instancia"
    );
    assert_eq!(
        code_ttl(env, &w.treasury),
        new_entry_ttl(env) + step,
        "Wasm nuevo"
    );
    assert_eq!(
        code_ttl(env, &twin),
        old_wasm,
        "el Wasm anterior no se toca"
    );
}
