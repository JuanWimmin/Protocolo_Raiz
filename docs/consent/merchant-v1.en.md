# Consent to register a merchant on RAÍZ

Version 1. Read this text before you register as a merchant. If you accept it, the app sends the registration data to the server of the RAÍZ operator, which registers the merchant on the Stellar blockchain.

## What stays public forever

The registration is written on the blockchain. Anyone can read this data, now and in the future:

- The address of your wallet, the one that receives payments.
- The territory you register in.
- The category of your business.
- The cell of your location: a square one thousandth of a degree on each side, about 111 m from north to south and at most 111 m from east to west. The phone rounds the position you choose before sending it: neither the operator's server nor the blockchain receives the exact point.
- The name of the business, if you give one. It is optional: if you leave the field empty, it is not sent. Do not put personal data in it.
- A code (hash) that identifies the version of this text that you accepted.
- The date and time of the registration.

Neither you nor the operator can erase this data from the history of the blockchain, and anyone can copy it. The payments you receive are public too: your address, the territory, the price and the contribution of each payment.

## Who asserts your consent

The registration is sent and signed by the RAÍZ operator, not by your wallet. When it registers you, the operator asserts that you accepted this text. No signature of yours proves it.

## How to deregister

Withdrawing your consent means deregistering as a merchant. You can do it on your own, by signing with your wallet a call to the deregister_merchant function of the contract, or the operator can do it. After you deregister, you no longer appear in the territory list and you cannot receive payments through RAÍZ. The deregistration is also public on the blockchain.

Deregistering does not erase what was already published: the registration, its data and the payments stay in the history of the blockchain, and the copies others have made do not disappear.

## Off the blockchain

To register you, the app sends this data to the operator's server, which also sees the IP address of your connection. If you search for your address on the map, the text you type goes to Mapbox, the map provider. The map is also loaded from Mapbox, which therefore sees which area you look at.
