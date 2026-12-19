# Local wallet signature helper

Development source added 23 November 2026. This is an optional desktop browser helper for the native app's existing file exchange. It is not embedded in Android and does not implement native Connect Wallet. No Reown account or SDK is needed for this file-based helper.

Start it from the Photo Mitra project directory:

```sh
python3 scripts/serve_wallet_signer.py
```

Open `http://127.0.0.1:8766/` in a browser with a trusted Ethereum wallet extension. The server binds only to loopback and serves three fixed assets. It accepts no uploads, does not proxy wallet RPC and disables request logging. Its response headers prevent embedding and page-initiated network connections. The selected extension controls its own wallet/network behavior.

1. Open Optional wallet verification in the Android account profile or Wallet proof for offline pairing. Enter the intended wallet address and export a fresh signing request.
2. Move that public request file to the computer using a method you choose. It contains the wallet address, public device identifier, nonce and validity times. Account requests also include a random, installation-local account binding. Avoid a public transfer destination if you want that association to remain private.
3. Open the request in the helper. Select the extension you trust, connect and ensure its active account matches the displayed address.
4. Review the purpose and device identifier. Check the consent box and use Review signature in wallet. The wallet must support `eth_signTypedData_v4` with an EOA signature.
5. Download `PhotoMitra-wallet-response.json`, move it to the phone and use Import wallet response. Android's separate Verify action still checks the exact saved nonce, signer, device and expiry.

The request is valid for 15 minutes. The helper accepts the exact EIP-712 schemas for version 1 offline pairing and version 2 account verification. It checks the domain and purpose, then rebuilds the permitted message fields. It accepts at most 8192 bytes of UTF-8 request data. The response contains only nonce and signature, compatible with Android's 2048-byte import limit. The helper checks signature format/canonical bounds; it does not independently recover the signer. Android performs cryptographic verification.

The domain salt was derived using the same installed Web3j 4.12.3 `Hash.sha3String("Photo Mitra Ethereum device identity v1")` as the Kotlin source. Schema/domain constants must be updated together if the native protocol changes. No custom hashing or signing cryptography is implemented in JavaScript.

Wallet selection uses EIP-6963 announcements with an injected-provider fallback. Names are self-reported, not verified extension identities. Announced icons, markup and URLs are never rendered. An account/network/disconnect event clears local connection/results and requires review again. Provider calls have a 60-second UI deadline; this cannot cancel a wallet prompt. After timeout the page blocks further actions and asks the user to dismiss the pending prompt before reloading. Request expiry, replacement and account changes prevent downloading a stale response.

The helper uses no cookies, localStorage, remote libraries or analytics. Request/response values remain in page memory until cleared or the page is left. The user explicitly downloads the response. Clear this page does not revoke wallet permissions or erase downloaded/copied files. Photos, face references, contacts, wallet seeds and private keys are never requested by this helper.

## Verification status

JavaScript syntax and mock-provider checks passed for both request versions, a mismatched domain, extra fields, expiry and an active account change during signing. Test an actual wallet extension with a disposable account before relying on interoperability. Android performs the final signature verification.

The need-blockchain boundary remains an off-chain wallet/device signature. No transaction, token allowance, RPC subscription, on-chain registry or paid provider was added. Native provider setup remains pending at the Reown sign-in page.

Official references reviewed 23 November 2026:

- [EIP-1193 provider API](https://eips.ethereum.org/EIPS/eip-1193).
- [EIP-6963 provider discovery](https://eips.ethereum.org/EIPS/eip-6963).
- [MetaMask typed-data signing](https://docs.metamask.io/metamask-connect/evm/guides/sign-data/).
- [EIP-712 typed structured data](https://eips.ethereum.org/EIPS/eip-712).
