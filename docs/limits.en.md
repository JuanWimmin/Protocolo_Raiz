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

They have limits of their own:

- **The money is set aside beforehand, online, and stays locked.** Whatever is left can be recovered after about three days, not before.
- **The phone needs Android 12 and has to keep the keys in its hardware.** On some phones the hardware makes sure each key is used only once (level A); on others, Android does (level B). The app says which one applies. At level B, a modified phone could sign many payments with the same key: the first one to reach the contract is paid, and the other merchants lose theirs.
- **Until the merchant collects it, the payment is a signed promise.** If it is not collected in time it is no longer valid, and whoever paid can take that money back.
- **After restarting the phone with no signal, the app cannot tell whether the deadline to pay has passed.** It warns about it and lets the person pay: the merchant is the one who checks it. Once the signal is back, it can tell again.
- **Anyone holding the unlocked phone can pay with the money set aside,** even if the wallet uses a passkey. With the app's biometric lock, which is turned on in Profile, every payment asks for fingerprint, face or PIN. But it can be turned off there without them: it does not stop someone who takes the phone with the app already open.
- **The merchant must have used the app online in the last 24 hours, and must not have restarted the phone since.** Otherwise the app cannot tell whether a payment is still in time, and does not accept it. My charges says until what time it can.
- **Two phones with no signal cannot warn each other.** Whoever pays can show the same QR at two tills, and both accept it. It is collected only once.
- **Automatic collection depends on the phone.** Some close apps to save battery. The app says before when it is best to open it online, and another phone with the app and signal can collect it.
- **Collecting from the app needs the RAÍZ relayer or, if it fails, Friendbot, which exists only on testnet.** The relayer pays the network fee. If it does not collect the payment, the phone does, from a new account that gets XLM from Friendbot. Neither the merchant nor whoever helps pays anything. If both fail, the app says so and keeps trying. Outside the app, any account with XLM can collect it. With real money, someone would have to provide that second fee.
- **The person does not get the points.** They stay in the `pocket` contract.
- **After uninstalling the app you need the pocket identifier** to ask for whatever is left. The app shows it, and anyone can ask with it: the money always goes back to the wallet that set it aside.

## Other lists

There are two more lists. The limits of the contracts, each with its value and its test, are in [contracts/limits.md](contracts/limits.md). The limits of the deposit with the test anchor are in [sep10-sep24-limits.md](sep10-sep24-limits.md).
