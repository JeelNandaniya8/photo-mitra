"use strict";

// Local EOA signing bridge, not a general-purpose typed-data signer. No dependencies.
(() => {
  const el = (id) => document.getElementById(id);
  const DEVICE_PURPOSE = "Bind this Photo Mitra device key to my wallet";
  const ACCOUNT_PURPOSE = "Link my wallet to this Photo Mitra account and device";
  // Web3j 4.12.3 Hash.sha3String of the exact domain string in EthereumIdentity.kt.
  const SALT = "0xdfe050ebf786e51570b0dcd82a80737ad1f80080f524a9680afa3af353beb9c3";
  const TYPES = {
    EIP712Domain: [{name:"name",type:"string"},{name:"version",type:"string"},{name:"chainId",type:"uint256"},{name:"salt",type:"bytes32"}],
    DeviceIdentity: [{name:"wallet",type:"address"},{name:"deviceKeyId",type:"bytes32"},{name:"nonce",type:"bytes32"},{name:"issuedAt",type:"uint256"},{name:"expiresAt",type:"uint256"},{name:"purpose",type:"string"}],
  };
  const ORDER = BigInt("0xfffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141");
  const providers = new Map();
  const seenProviders = new WeakSet();
  let request = null, provider = null, account = null, result = null;
  let busy = false, locked = false, generation = 0, detach = () => {};
  const notice = (message) => { el("status").textContent = message; };
  const requireValue = (condition) => { if (!condition) throw new Error("Invalid Photo Mitra request"); };
  const exactKeys = (value, names) => {
    requireValue(value !== null && typeof value === "object" && !Array.isArray(value));
    requireValue(JSON.stringify(Object.keys(value).sort()) === JSON.stringify([...names].sort()));
  };
  const fresh = (value) => {
    const now = Math.floor(Date.now()/1000);
    return value && now >= Number(value.message.issuedAt) && now < Number(value.message.expiresAt);
  };
  function validate(value) {
    exactKeys(value, ["types","primaryType","domain","message"]);
    const type = value.primaryType;
    requireValue(type === "DeviceIdentity" || type === "AccountDeviceIdentity");
    const isAccount = type === "AccountDeviceIdentity";
    const version = isAccount ? "2" : "1";
    const purpose = isAccount ? ACCOUNT_PURPOSE : DEVICE_PURPOSE;
    const fields = isAccount ? [...TYPES.DeviceIdentity,{name:"accountBinding",type:"bytes32"}] : TYPES.DeviceIdentity;
    const types = {EIP712Domain:TYPES.EIP712Domain,[type]:fields};
    exactKeys(value.types, Object.keys(types));
    for (const [name, schema] of Object.entries(types)) {
      requireValue(Array.isArray(value.types[name]) && value.types[name].length === schema.length);
      value.types[name].forEach((field,index) => {
        exactKeys(field,["name","type"]);
        requireValue(field.name === schema[index].name && field.type === schema[index].type);
      });
    }
    exactKeys(value.domain,["name","version","chainId","salt"]);
    requireValue(value.domain.name === "Photo Mitra" && value.domain.version === version &&
      value.domain.chainId === "11155111" && value.domain.salt === SALT);
    const m = value.message;
    exactKeys(m, fields.map(field => field.name));
    requireValue(typeof m.wallet === "string" && /^0x[0-9a-f]{40}$/.test(m.wallet) && m.wallet !== "0x"+"0".repeat(40));
    for (const name of ["deviceKeyId","nonce"]) requireValue(typeof m[name] === "string" && /^0x[0-9a-f]{64}$/.test(m[name]));
    requireValue(m.nonce !== "0x"+"0".repeat(64) && m.purpose === purpose);
    if (isAccount) requireValue(typeof m.accountBinding === "string" &&
      /^0x[0-9a-f]{64}$/.test(m.accountBinding) && m.accountBinding !== "0x"+"0".repeat(64));
    for (const name of ["issuedAt","expiresAt"]) requireValue(typeof m[name] === "string" && /^(0|[1-9][0-9]{0,11})$/.test(m[name]));
    requireValue(Number(m.expiresAt)-Number(m.issuedAt) === 900 && Number(m.expiresAt) <= 253402300799);
    requireValue(fresh(value));
    // Rebuild the only permitted payload. Never forward extra imported objects to a wallet.
    const message = {wallet:m.wallet,deviceKeyId:m.deviceKeyId,nonce:m.nonce,issuedAt:m.issuedAt,expiresAt:m.expiresAt,purpose};
    if (isAccount) message.accountBinding = m.accountBinding;
    return Object.freeze({types,primaryType:type,domain:{name:"Photo Mitra",version,chainId:"11155111",salt:SALT},message});
  }
  function update() {
    const ready = !busy && !locked && fresh(request);
    el("request-file").disabled = busy || locked;
    el("wallet-provider").disabled = busy || locked;
    el("connect").disabled = !ready || !providers.has(el("wallet-provider").value);
    el("consent").disabled = !ready || !account;
    el("sign").disabled = !ready || !account || !el("consent").checked || !!result;
    el("download").disabled = !ready || !result;
    el("clear").disabled = busy || locked;
    el("connected").textContent = account ? "Connected: "+account : "";
  }
  function invalidateWallet() {
    generation++; account = null; result = null; el("consent").checked = false;
    detach(); detach = () => {}; provider = null;
  }
  function clear() {
    invalidateWallet(); request = null;
    el("request-file").value = ""; el("details").hidden = true;
    for (const id of ["purpose","wallet-address","device-id","signing-domain","expiry"]) el(id).textContent = "";
    update();
  }
  async function rpc(selected, method, params) {
    let timer;
    try {
      return await Promise.race([
        Promise.resolve().then(() => selected.request({method,params})),
        new Promise((_,reject) => { timer = setTimeout(() => {
          locked = true;
          reject(new Error("wallet-timeout"));
        },60_000); }),
      ]);
    } finally { clearTimeout(timer); }
  }
  async function operation(run) {
    if (busy || locked) return;
    busy = true; update();
    try { await run(); }
    catch (error) {
      result = null;
      if (locked) notice("The wallet did not respond. Dismiss its pending request before reloading this page. A timeout cannot cancel a wallet prompt.");
      else if (error?.code === 4001) notice("Request declined in your wallet. No response was saved.");
      else notice("Couldn’t complete this step. Check the request expiry, selected account and wallet support, then try again.");
    } finally { busy = false; update(); }
  }
  function addProvider(key, name, candidate) {
    if (!candidate || typeof candidate !== "object" || typeof candidate.request !== "function" ||
        providers.size >= 16 || seenProviders.has(candidate)) return;
    seenProviders.add(candidate);
    const option = document.createElement("option"); option.value = key;
    option.textContent = String(name).replace(/[\x00-\x1f\x7f]/g,"").slice(0,64);
    providers.set(key,candidate); el("wallet-provider").append(option); update();
  }
  window.addEventListener("eip6963:announceProvider",(event) => {
    try {
      const detail = event.detail;
      if (typeof detail?.info?.uuid !== "string" || !/^[0-9a-f-]{36}$/i.test(detail.info.uuid) ||
          typeof detail.info.name !== "string" || providers.has(detail.info.uuid)) return;
      // Never render extension-supplied icons, markup or URLs.
      addProvider(detail.info.uuid,detail.info.name,detail.provider);
    } catch { /* Ignore malformed untrusted provider announcements. */ }
  });
  window.dispatchEvent(new Event("eip6963:requestProvider"));
  try { addProvider("injected","Browser-injected wallet (legacy)",window.ethereum); } catch { /* No wallet. */ }
  el("request-file").addEventListener("change",() => operation(async () => {
    const file = el("request-file").files?.[0];
    invalidateWallet(); request = null; el("details").hidden = true;
    requireValue(file && file.size > 0 && file.size <= 8192);
    const bytes = await file.arrayBuffer();
    requireValue(bytes.byteLength <= 8192);
    request = validate(JSON.parse(new TextDecoder("utf-8",{fatal:true}).decode(bytes)));
    el("purpose").textContent = request.message.purpose;
    el("wallet-address").textContent = request.message.wallet;
    el("device-id").textContent = request.message.deviceKeyId;
    el("signing-domain").textContent = "Photo Mitra · Version "+request.domain.version+" · Sepolia (11155111)";
    el("expiry").textContent = new Date(Number(request.message.expiresAt)*1000).toLocaleString();
    el("details").hidden = false;
    notice("Request loaded. Check these details, then choose your wallet.");
  }));
  el("wallet-provider").addEventListener("change",() => {
    invalidateWallet(); notice("Connect the selected wallet to continue."); update();
  });
  el("connect").addEventListener("click",() => operation(async () => {
    invalidateWallet(); requireValue(fresh(request));
    const selected = providers.get(el("wallet-provider").value);
    requireValue(selected);
    const ticket = generation;
    const accounts = await rpc(selected,"eth_requestAccounts",[]);
    requireValue(ticket === generation && fresh(request) && Array.isArray(accounts) && typeof accounts[0] === "string" &&
      accounts[0].toLowerCase() === request.message.wallet);
    provider = selected; account = request.message.wallet;
    const changed = () => { invalidateWallet(); notice("Wallet connection changed. Reconnect and review the request again."); update(); };
    if (typeof selected.on === "function" && typeof selected.removeListener === "function") {
      selected.on("accountsChanged",changed); selected.on("chainChanged",changed); selected.on("disconnect",changed);
      detach = () => { for (const event of ["accountsChanged","chainChanged","disconnect"]) {
        try { selected.removeListener(event,changed); } catch { /* Untrusted provider cleanup. */ }
      } };
    }
    notice("Wallet address matches. Review the details and confirm before signing.");
  }));
  el("consent").addEventListener("change",update);
  el("sign").addEventListener("click",() => operation(async () => {
    requireValue(fresh(request) && provider && account && el("consent").checked);
    const selected = provider, ticket = generation, expected = request;
    const accounts = await rpc(selected,"eth_accounts",[]);
    requireValue(ticket === generation && Array.isArray(accounts) && typeof accounts[0] === "string" && accounts[0].toLowerCase() === expected.message.wallet && fresh(expected));
    const signature = await rpc(selected,"eth_signTypedData_v4",[expected.message.wallet,JSON.stringify(expected)]);
    requireValue(ticket === generation && request === expected && fresh(expected) && typeof signature === "string" && /^0x[0-9a-fA-F]{130}$/.test(signature));
    const r = BigInt("0x"+signature.slice(2,66)), s = BigInt("0x"+signature.slice(66,130)), v = signature.slice(130).toLowerCase();
    requireValue(r > 0n && r < ORDER && s > 0n && s <= ORDER/2n && (v === "1b" || v === "1c"));
    // Do not rely solely on extension events: recheck after the approval prompt too.
    const after = await rpc(selected,"eth_accounts",[]);
    requireValue(ticket === generation && request === expected && fresh(expected) && Array.isArray(after) &&
      typeof after[0] === "string" && after[0].toLowerCase() === expected.message.wallet);
    result = {nonce:expected.message.nonce,signature};
    notice("Response received. Download it and import it in Photo Mitra before the request expires. Android still needs to verify the signature.");
  }));
  el("download").addEventListener("click",() => {
    if (busy || locked || !result || !fresh(request)) return;
    const url = URL.createObjectURL(new Blob([JSON.stringify(result)],{type:"application/json"}));
    const link = document.createElement("a"); link.href = url; link.download = "PhotoMitra-wallet-response.json";
    link.click(); setTimeout(() => URL.revokeObjectURL(url),1000);
  });
  el("clear").addEventListener("click",() => { if (!busy && !locked) { clear(); notice("Request and response cleared from this page. Downloaded files and wallet permissions are unchanged."); } });
  setInterval(() => {
    if (request && !fresh(request) && !busy) {
      clear(); notice("The request expired or the clock changed. Export a fresh request from Android.");
    }
  },1000);
  window.addEventListener("pagehide",clear);
  update();
})();
