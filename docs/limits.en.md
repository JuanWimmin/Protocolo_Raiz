# RAÍZ v2 limits

What RAÍZ does not do, does not guarantee or does not protect. Read it before you try the app, review the delivery or set up a territory. In Spanish: [limits.md](limits.md).

The fifteen limits are those of section 13 of the SOW 2 plan, translated one by one. That plan is not in the repository: where the text says "this plan", it means that document. If the two languages differ, the Spanish text rules.

1. Testnet only, no security audit, not suitable for real money.
2. Whoever holds the admin key can change the code of the five contracts. There is no delay and no second signature.
3. The operator account registers merchants, and issues and revokes credentials. Whoever issues the credentials decides who votes on future proposals.
4. Payments are not private. The RAÍZ event does not carry the payer, but the transaction envelope and the token events do.
5. The merchant's consent is asserted by the operator; no signature by the merchant proves it. Merchants can deregister themselves; what is already published on chain is not erased.
6. Coordinates are a cell of one thousandth of a degree, about 111 m on a side in latitude. The name, if given, is public.
7. The invitation code is a bearer code and does not prove control of the address.
8. IP addresses are pseudonymized, not anonymized.
9. Keeping the contracts alive costs rent, mostly because of their Wasm. The figures in this plan are from testnet on 8 December 2026; on another network they have to be measured.
10. If nobody pays that rent, the entries are archived, and the next transaction that touches them pays for restoring them.
11. Only one relayer instance per signing account. `node:sqlite` is a "release candidate" in Node 24.
12. The event index can have gaps if the relayer was down for longer than the RPC keeps events; gaps are reported.
13. We do not claim bit-for-bit reproducibility of the relayer image or of the APK. For the Wasm files, only if the `verify-build` job checks it.
14. Version 0.5.0 does not update over 0.4.0: you have to uninstall, and the local wallets of 0.4.0 are lost if they were not exported.
15. The metric is from testnet, with test payments. It does not measure the behavior of real visitors.

## Where each one is explained

The linked documents are in Spanish.

| Limit | What else to know | Where |
|---|---|---|
| 2 | The same key can change the code of `pocket`, the deferred payment contract, which holds whatever is in the open pockets. There is no function to change the admin. What the admin can do, function by function | [contracts/roles.md](contracts/roles.md#lo-que-puede-el-admin) |
| 3 | The operator account also registers territories and rewards, deregisters merchants and moves funds between the Pool and the yield adapter. It does not issue credentials in a territory that has its own admin | [contracts/roles.md](contracts/roles.md#un-relayer-comprometido) |
| 4 | Points and reward redemptions are also stored on chain under the payer's address | [data-inventory.md](data-inventory.md#lo-que-es-público-para-siempre), [contracts/limits.md](contracts/limits.md#privacidad-más-allá-del-evento-de-pago) |
| 5 | The contract accepts a deregistration signed by the merchant, but the app does not offer it: today merchants ask whoever operates the territory | [architecture.md](architecture.md#registro-y-baja-de-comercio), [consent/README.md](consent/README.md) |
| 6 | The app rounds the position before it sends it to the relayer | [consent/README.md](consent/README.md) |
| 7 | Whoever hands out the codes checks who gets them. RAÍZ does not | [architecture.md](architecture.md#invitación-y-credencial) |
| 8 | While the salt of the day exists, two days, whoever has the relayer database can undo the pseudonym | [Relayer data inventory](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/data-inventory.md#la-ip-del-cliente) |
| 9 and 10 | What was measured, with its transactions, and who pays | [ttl.md](ttl.md) |
| 11 | Two relayers on the same account break each other's transactions | [Relayer deployment](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/deployment.md#base-de-datos-sqlite) |
| 12 | The testnet RPC keeps about 7 days of events. A gap is never filled | [Relayer operations](https://github.com/JuanWimmin/raiz-relayer/blob/main/docs/operations.md#huecos) |
| 13 | `verify-build` rebuilds the Wasm files on every pull request and, once a deployment is published, compares them with the deployed ones | [deployment.md](deployment.md#los-contratos) |
| 14 | The app has no export option. A seed phrase wallet is recovered with the 12 words written down when it was created | [deployment.md](deployment.md#la-app) |
| 15 | It counts payments, not people | [metric.md](metric.md#límites) |

## Testnet is reset

The Stellar test network is wiped completely a few times a year. The contracts, the merchants, the credentials, the balances and the transactions cited in the evidence go with it. Its documentation says that resets are announced at least two weeks ahead, that none is left for 2026 and that the dates for 2027 have not been announced ([Stellar, read on 17 December 2026](https://developers.stellar.org/docs/networks)).

After a reset, the contracts have to be deployed again and the territory registered again. A new version of the app is also needed, because the contract addresses are inside it ([deployment.md](deployment.md)).

## The payment history lives on the phone

A payment event does not carry the address of whoever paid, so the payments to merchants shown in the app are the ones it saved itself. They are lost when you sign out and when the app is uninstalled. The merchants, territories and contributions on the RAÍZ Passport go back to zero with them; the balance and the points do not change. If Android closes the app while a payment is being sent, that payment may go through and never appear in the history. The balance does reflect it.

## Offline payments

They have limits of their own. Starting with the version after 0.6.0-beta.1, the app shows these in “Good to know”, in the same words:

<!-- Desde aquí escribe scripts/sync_risks.py (en): no se edita a mano. -->

- **This is a test, not real money.** RAÍZ runs on Stellar's test network, and nobody has audited its security. Whoever administers the contract that holds the money set aside can change its rules at any time.
- **It isn't a private payment.** Anyone can see on the network which account set the money aside and which merchants collected it, how much and when. It can't be erased.

**If you're paying**

- **The money you set aside is locked.** You can only use it to pay offline. About three days later you can take back what's left, with a button, and not before. Don't uninstall the app until then.
- **A signed payment can't be cancelled.** It's good until its deadline. If the merchant says it didn't work, show them the same QR, in My envelopes: it can't be collected twice. If you sign another one, they can collect both.
- **With your phone unlocked, someone else can pay.** They can spend the money you've set aside. Turn on the biometric lock in Profile: every payment will ask for your fingerprint, face or PIN.

**If you're collecting**

- **Until you see “Collected”, it's a promise.** If the payment doesn't reach the network by its deadline, it's worth nothing and the payer gets the money back. Open the app with internet as soon as you can. What you risk is the total you've accepted that hasn't been collected yet.
- **Offline, you can't tell if a payment was already used.** The same QR can be shown at two of your tills, and it's collected only once. At level A, the paying phone's hardware won't sign another payment with the same key. At level B Android is in charge of that: a modified phone could sign two, and only the first to reach the network gets paid.
- **RAÍZ's receipt doesn't confirm the payment.** It says what RAÍZ saw when signing it: that the money was set aside, and the phone's level. It can be old. And it could be false if someone stole RAÍZ's key, or a phone maker's. With internet, the app checks the network.

<!-- Hasta aquí escribe scripts/sync_risks.py. -->

And there are more:

- **To pay, the phone needs Android 12 and has to keep the keys in its hardware.** The app checks it before setting the money aside, and says which level the phone is, A or B.
- **After restarting the phone with no signal, the app cannot tell whether the deadline to pay has passed.** It warns about it and lets the person pay: the merchant is the one who checks it. Once the signal is back, it can tell again.
- **The biometric lock is off by default.** While it is off, the money set aside can be spent, even if the wallet uses a passkey: the fingerprint is asked for when setting it aside. Up to 0.6.0-beta.1, once on, it can be turned off without being asked for anything: it does not stop someone who takes the phone with the app already open. In later versions, turning it off asks for fingerprint, face or PIN.
- **The merchant must have used the app online in the last 24 hours, and must not have restarted the phone since.** Otherwise the app cannot tell whether a payment is still in time, and does not accept it. My charges says until what time it can.
- **Automatic collection depends on the phone.** Some close apps to save battery. The app says before when it is best to open it online, and another phone with the app and signal can collect it.
- **Collecting from the app needs the RAÍZ relayer or, if it fails, Friendbot, which exists only on testnet.** The relayer pays the network fee. If it does not collect the payment, the phone does, from a new account that gets XLM from Friendbot. Neither the merchant nor whoever helps pays anything. If both fail, the app says so and keeps trying. Outside the app, any account with XLM can collect it. With real money, someone would have to provide that second fee.
- **The person does not get the points.** They stay in the `pocket` contract.
- **After uninstalling the app you need the pocket identifier** to ask for whatever is left. The app shows it, and anyone can ask with it: the money always goes back to the wallet that set it aside.
- **The phone works out the contribution shown offline.** The contract sets the final figure when the payment is collected. If the admin changed the 2% while money is set aside, the payments already signed with a contribution might not be collected: [what would happen (Spanish)](threat-model.md#el-pool-cambia-el-2-).

## Other lists

There are two more lists. The limits of the contracts, each with its value and its test, are in [contracts/limits.md](contracts/limits.md). The limits of the deposit with the test anchor are in [sep10-sep24-limits.md](sep10-sep24-limits.md).
